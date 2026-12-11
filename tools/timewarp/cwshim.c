// Time dilation for the grader's real-time scenario JVMs (grader README, "Time dilation"): an
// LD_PRELOAD shim loaded IN FRONT OF libfaketime ("cwshim.so:libfaketime.so.1").
//
// libfaketime (0.9.10, Ubuntu 24.04; up to 0.9.12 upstream) does not wrap the glibc 2.30+ calls
// that take an absolute deadline on a chosen clock: pthread_cond_clockwait and
// pthread_mutex_clocklock, which libstdc++ uses for std::condition_variable::wait_until /
// wait_for (steady_clock) and timed mutexes; sem_clockwait (std::counting_semaphore) and
// pthread_rwlock_clock{rd,wr}lock likewise. WPILib's HAL notifier (every TimedRobot loop and
// Notifier) and Phoenix 6's sim threads wait that way. Under libfaketime the deadline was computed
// from the FAKE clock, so the kernel, which compares it with the real one, waits forever (or not at
// all): stock libfaketime hangs a Phoenix + WPILib program. This shim converts the deadline:
//
//     real_deadline = real_now + (fake_deadline - fake_now) / rate
//
// fake_now comes from clock_gettime as libfaketime fakes it; real_now from glibc's own
// clock_gettime, looked up in libc.so.6 itself so neither libfaketime's clock_gettime nor (when it
// is built with INTERCEPT_SYSCALL) its syscall() wrapper can fake it. The rate is libfaketime's:
// the number after "x" in FAKETIME (the grader sets FAKETIME="+0 x<N>").
//
// Matched to libfaketime 0.9.10 (tools/timewarp/setup.sh pins that build): a libfaketime that wraps
// one of these calls itself (later snapshots wrap sem_clockwait) would get the deadline converted twice.
// Build: gcc -O2 -shared -fPIC -o cwshim.so cwshim.c -ldl   (tools/timewarp/setup.sh)
// The grader's self-check (ScenarioMain, TimeWarp) fails the job if dilation is broken anyway.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <semaphore.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

static double rate(void) {
  static double r = 0;
  if (r == 0) {
    const char *e = getenv("FAKETIME");
    const char *x = e ? strchr(e, 'x') : NULL;
    double v = x ? atof(x + 1) : 1.0;
    r = v > 0 ? v : 1.0;
  }
  return r;
}

static int (*libc_cg)(clockid_t, struct timespec *);

// resolved once at load, before any thread waits
__attribute__((constructor)) static void cwshim_init(void) {
  rate();
  void *h = dlopen("libc.so.6", RTLD_LAZY | RTLD_NOLOAD);
  if (h) libc_cg = (int (*)(clockid_t, struct timespec *))dlsym(h, "clock_gettime");
}

// glibc's clock_gettime, never libfaketime's
static int real_clock(clockid_t clk, struct timespec *ts) {
  if (libc_cg) return libc_cg(clk, ts);
  return (int)syscall(SYS_clock_gettime, clk, ts);
}

static void to_real(clockid_t clk, const struct timespec *abs, struct timespec *out) {
  struct timespec fake_now, real_now;
  clock_gettime(clk, &fake_now); // faked by libfaketime
  real_clock(clk, &real_now);
  double rem = (double)(abs->tv_sec - fake_now.tv_sec) + (abs->tv_nsec - fake_now.tv_nsec) * 1e-9;
  if (rem < 0) rem = 0;
  if (rem > 3.1536e8) rem = 3.1536e8; // clamp far-future sentinel deadlines to 10 years to avoid overflow
  rem /= rate();
  long long ns = (long long)real_now.tv_nsec + (long long)((rem - (long long)rem) * 1e9);
  out->tv_sec = real_now.tv_sec + (time_t)rem + ns / 1000000000LL;
  out->tv_nsec = ns % 1000000000LL;
}

#define NEXT(name) \
  static __typeof__(name) *real; \
  if (!real) real = (__typeof__(name) *)dlsym(RTLD_NEXT, #name); \
  if (!real) return ENOSYS;

int pthread_cond_clockwait(pthread_cond_t *c, pthread_mutex_t *m, clockid_t clk, const struct timespec *abs) {
  NEXT(pthread_cond_clockwait)
  struct timespec r;
  to_real(clk, abs, &r);
  return real(c, m, clk, &r);
}

int pthread_mutex_clocklock(pthread_mutex_t *m, clockid_t clk, const struct timespec *abs) {
  NEXT(pthread_mutex_clocklock)
  struct timespec r;
  to_real(clk, abs, &r);
  return real(m, clk, &r);
}

int pthread_rwlock_clockrdlock(pthread_rwlock_t *l, clockid_t clk, const struct timespec *abs) {
  NEXT(pthread_rwlock_clockrdlock)
  struct timespec r;
  to_real(clk, abs, &r);
  return real(l, clk, &r);
}

int pthread_rwlock_clockwrlock(pthread_rwlock_t *l, clockid_t clk, const struct timespec *abs) {
  NEXT(pthread_rwlock_clockwrlock)
  struct timespec r;
  to_real(clk, abs, &r);
  return real(l, clk, &r);
}

int sem_clockwait(sem_t *s, clockid_t clk, const struct timespec *abs) {
  static __typeof__(sem_clockwait) *real;
  if (!real) real = (__typeof__(sem_clockwait) *)dlsym(RTLD_NEXT, "sem_clockwait");
  if (!real) {
    errno = ENOSYS;
    return -1;
  }
  struct timespec r;
  to_real(clk, abs, &r);
  return real(s, clk, &r);
}
