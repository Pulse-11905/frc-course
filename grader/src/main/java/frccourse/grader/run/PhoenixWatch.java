package frccourse.grader.run;

import com.ctre.phoenix6.BaseStatusSignal;
import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.controls.ControlRequest;
import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.ControlModeValue;
import com.ctre.phoenix6.signals.DeviceEnableValue;
import org.wpilib.driverstation.MatchState;
import org.wpilib.driverstation.RobotState;
import org.wpilib.driverstation.Alliance;
import org.wpilib.driverstation.MatchType;
import org.wpilib.driverstation.DriverStationErrors;
import org.wpilib.driverstation.DriverStation;
import org.wpilib.system.RobotController;
import frccourse.grader.instrument.PhoenixDevices;
import frccourse.world.World;
import frccourse.world.io.PhoenixTalonPort;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Real time: a low-priority daemon thread that, every {@value #PERIOD_MS} ms, compares each robot Talon's last
 * applied control request (the robot's own handle, found through {@link PhoenixDevices}) with what
 * the simulated device reports through the world's handle, and feeds {@link CommandWatch} (host
 * stalls in Phoenix's simulator threads). It also samples the machine: CPUs, system CPU load and
 * load average (is the runner starved?), and records the JVM's garbage-collection pauses (a stall
 * that coincides with one is the JVM's, not the machine's: a heap setting would fix it).
 *
 * <p>Kept light on purpose: a first version (100 Hz, every device, eight signals each at 100 Hz)
 * made Phoenix's sim busier and, on GitHub's 4-vCPU runners, the world's physics thread then
 * sometimes waited on Phoenix while the robot loop ran on. Now: {@value #PERIOD_MS} ms, only
 * devices the robot is driving, two signals at their existing rates (ControlMode at the world
 * port's 50 Hz), the applied voltage the physics thread already read, and the limit faults only
 * when an open-loop output looks frozen. Reads only; changes nothing the robot sees except that the
 * world's handle asks for its few status signals at 100 Hz.
 */
public final class PhoenixWatch {
  static final int PERIOD_MS = 50;

  private final World world;
  private final LongSupplier enableUs;
  private final CommandWatch watch = new CommandWatch(500);
  private final Map<Integer, Device> devices = new LinkedHashMap<>();
  private volatile boolean running;
  private Thread thread;
  private volatile String off;
  private long lastEnableUs = -1;
  private boolean wasEnabled;
  private int samples;
  private double ageMax;
  // the machine
  private final int cpus = Runtime.getRuntime().availableProcessors();
  private double cpuMax = -1, cpuSum;
  private double loadMax = -1;
  private int cpuSamples;
  private long nextCpuNanos;
  /** Stop-the-world GC pauses: {start FPGA µs, duration ms}. */
  private final List<double[]> gcPauses = new ArrayList<>();
  private long uptimeToFpgaUs;

  private record Device(int id, PhoenixTalonPort port, StatusSignal<DeviceEnableValue> enable,
      StatusSignal<ControlModeValue> mode, StatusSignal<Double> reference, BaseStatusSignal[] limits,
      BaseStatusSignal[] both) {}

  /** Per device: the robot's last closed-loop target and when (Phoenix time, s) it changed. */
  private final Map<Integer, double[]> targets = new LinkedHashMap<>();
  /** Per device: the robot's last request (name and fields) and when (Phoenix time, s) it changed. */
  private final Map<Integer, Object[]> commands = new LinkedHashMap<>();

  public PhoenixWatch(World world, LongSupplier enableUs) {
    this.world = world;
    this.enableUs = enableUs;
  }

  public synchronized void start() {
    listenGc();
    try {
      for (int id : world.motorIds()) {
        PhoenixTalonPort p = world.phoenixTalon(id);
        if (p == null) continue;
        TalonFX t = p.talon();
        BaseStatusSignal[] limits = {t.getFault_StatorCurrLimit(false), t.getFault_SupplyCurrLimit(false),
            t.getFault_ForwardSoftLimit(false), t.getFault_ReverseSoftLimit(false), t.getFault_ForwardHardLimit(false),
            t.getFault_ReverseHardLimit(false)};
        var en = t.getDeviceEnable(false);
        var mode = t.getControlMode(false); // the world port keeps it at 50 Hz
        var ref = t.getClosedLoopReference(false); // at its default rate
        devices.put(id, new Device(id, p, en, mode, ref, limits, new BaseStatusSignal[] {en, mode, ref}));
      }
    } catch (Throwable t) {
      off = "couldn't read the devices: " + t;
      return;
    }
    running = true;
    thread = new Thread(this::loop, "course-phoenix-watch");
    thread.setDaemon(true);
    thread.setPriority(Thread.MIN_PRIORITY);
    thread.start();
  }

  public void stop() {
    running = false;
    Thread t = thread;
    if (t != null) {
      try {
        t.join(500);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private void listenGc() {
    try {
      uptimeToFpgaUs = (RobotController.getMonotonicTime() / 1000) - ManagementFactory.getRuntimeMXBean().getUptime() * 1000;
      for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
        if (!(gc instanceof javax.management.NotificationEmitter e)) continue;
        e.addNotificationListener((n, hb) -> {
          if (!com.sun.management.GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(n.getType())) {
            return;
          }
          var info = com.sun.management.GarbageCollectionNotificationInfo.from(
              (javax.management.openmbean.CompositeData) n.getUserData());
          if (info.getGcName().contains("Concurrent")) return; // runs beside the program, not a pause
          var gi = info.getGcInfo();
          synchronized (gcPauses) {
            if (gcPauses.size() < 10_000) gcPauses.add(new double[] {gi.getStartTime() * 1000.0 + uptimeToFpgaUs, gi.getDuration()});
          }
        }, null, null);
      }
    } catch (Throwable t) {
      // no GC notifications on this JVM: stalls just aren't attributed
    }
  }

  /** GC pauses as {from, to} seconds since enable ({@code enableUs} FPGA µs). */
  public List<double[]> gcPausesS(long enableUs) {
    List<double[]> out = new ArrayList<>();
    synchronized (gcPauses) {
      for (double[] p : gcPauses) {
        double from = (p[0] - enableUs) / 1e6;
        out.add(new double[] {from, from + p[1] / 1000});
      }
    }
    return out;
  }

  private void loop() {
    while (running) {
      try {
        poll();
      } catch (Throwable t) {
        off = "stopped: " + t;
        return;
      }
      try {
        Thread.sleep(PERIOD_MS);
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  /** The robot's own handle per CAN ID: the one that last applied a request (the world's excluded). */
  private Map<Integer, TalonFX> robotTalons() {
    Map<Object, Boolean> mine = new IdentityHashMap<>();
    for (Device d : devices.values()) mine.put(d.port().talon(), true);
    Map<Integer, TalonFX> out = new LinkedHashMap<>();
    for (Object o : PhoenixDevices.all()) {
      if (!(o instanceof TalonFX t) || mine.containsKey(t) || !devices.containsKey(t.getDeviceID())) continue;
      ControlRequest c = t.getAppliedControl();
      TalonFX prev = out.get(t.getDeviceID());
      boolean active = c != null && !CommandWatch.NEUTRAL_REQUESTS.contains(c.getName());
      if (prev == null || active) out.put(t.getDeviceID(), t);
    }
    return out;
  }

  private synchronized void poll() {
    long now = (RobotController.getMonotonicTime() / 1000);
    machine();
    long en0 = enableUs.getAsLong();
    if (en0 < 0) return;
    boolean enabled = RobotState.isEnabled();
    if (enabled && !wasEnabled) lastEnableUs = now;
    wasEnabled = enabled;
    Map<Integer, TalonFX> robot = robotTalons();
    for (Device d : devices.values()) {
      TalonFX r = robot.get(d.id());
      if (r == null) continue;
      ControlRequest c = r.getAppliedControl();
      String name = c == null ? null : c.getName();
      if (name == null || CommandWatch.NEUTRAL_REQUESTS.contains(name)) {
        watch.sample(d.id(), new CommandWatch.Sample((now - en0) / 1e6, enabled, 0, name, Double.NaN, true, null, 0,
            12, false, false)); // nothing asked of it: closes any open stretch
        continue;
      }
      BaseStatusSignal.refreshAll(d.both());
      double out = Double.NaN;
      if (c != null) {
        String o = c.getControlInfo().get("Output");
        if (o != null) {
          try {
            out = Double.parseDouble(o);
          } catch (NumberFormatException e) {
            // not a number: no open-loop check
          }
        }
      }
      // closed-loop position/velocity (not Motion Magic: its reference is the profile's): did the target arrive?
      double target = Double.NaN, devRef = Double.NaN;
      boolean fresh = false;
      if ((name.startsWith("Velocity") || name.startsWith("Position")) && c != null) {
        String tv = c.getControlInfo().get(name.startsWith("Velocity") ? "Velocity" : "Position");
        try {
          target = tv == null ? Double.NaN : Double.parseDouble(tv);
        } catch (NumberFormatException e) {
          target = Double.NaN;
        }
        double nowS = com.ctre.phoenix6.Utils.getCurrentTimeSeconds();
        double[] last = targets.get(d.id());
        if (last == null || last[0] != target) targets.put(d.id(), last = new double[] {target, nowS});
        if (d.reference().getStatus().isOK()) {
          devRef = d.reference().getValue();
          if (name.startsWith("Position") && Double.isFinite(target)) {
            // a continuous-wrap position (a swerve steer) may report the same angle a turn away
            double diff = devRef - target;
            devRef = target + (diff - Math.rint(diff));
          }
          fresh = d.reference().getTimestamp().getTime() > last[1] + 0.02;
        }
      } else {
        targets.remove(d.id());
      }
      // the device's mode is judged only in a frame newer than the robot's last change of request (a
      // mode frame comes every 20 ms; the device takes a moment): a change in flight isn't a stall.
      // A disabled device reports DisabledOutput here (DeviceEnable's own frames come too slowly).
      String key = name; // the mode changes only when the kind of request does
      double nowCmd = com.ctre.phoenix6.Utils.getCurrentTimeSeconds();
      Object[] lastCmd = commands.get(d.id());
      if (lastCmd == null || !key.equals(lastCmd[0])) commands.put(d.id(), lastCmd = new Object[] {key, nowCmd});
      boolean modeFresh = d.mode().getStatus().isOK()
          && d.mode().getTimestamp().getTime() > (double) lastCmd[1] + 0.02;
      double applied = d.port().lastMotorVolts();
      boolean limit = false;
      if ((name.equals("VoltageOut") || name.equals("DutyCycleOut")) && Double.isFinite(out)) {
        double want = name.equals("VoltageOut") ? out : out * d.port().busVolts();
        if (Math.abs(applied - want) > CommandWatch.OPEN_LOOP_TOLERANCE_V) {
          BaseStatusSignal.refreshAll(d.limits()); // only when the output looks off
          double nowS = com.ctre.phoenix6.Utils.getCurrentTimeSeconds();
          for (var l : d.limits()) {
            // a limit we can't see fresh can't be ruled out (fault frames come slowly): don't judge
            limit |= Boolean.TRUE.equals(((StatusSignal<?>) l).getValue())
                || !l.getStatus().isOK() || nowS - l.getTimestamp().getTime() > CommandWatch.STALE_S;
          }
        }
      }
      double age = d.mode().getStatus().isOK()
          ? Math.max(0, com.ctre.phoenix6.Utils.getCurrentTimeSeconds() - d.mode().getTimestamp().getTime()) : 0;
      ageMax = Math.max(ageMax, enabled ? age : 0);
      var s = new CommandWatch.Sample((now - en0) / 1e6, enabled, lastEnableUs < 0 ? 0 : (now - lastEnableUs) / 1e6,
          name, out, true, modeFresh ? d.mode().getValue().name() : null,
          applied, d.port().busVolts(), limit, world.motorDisconnected(d.id()),
          age, target, devRef, fresh);
      watch.sample(d.id(), s);
    }
    samples++;
  }

  private void machine() {
    long t = System.nanoTime();
    if (t < nextCpuNanos) return;
    nextCpuNanos = t + 500_000_000L;
    var os = ManagementFactory.getOperatingSystemMXBean();
    double load = os.getSystemLoadAverage();
    if (load >= 0) loadMax = Math.max(loadMax, load);
    if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
      double cpu = sun.getCpuLoad();
      if (cpu >= 0) {
        cpuMax = Math.max(cpuMax, cpu);
        cpuSum += cpu;
        cpuSamples++;
      }
    }
  }

  /** Every Phoenix stretch so far, seconds since enable. */
  public synchronized List<HostStalls.Gap> gaps() {
    return watch.gaps();
  }

  /** For run.json: the machine, and whether the watch ran. */
  public synchronized Map<String, Object> json() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("cpus", cpus);
    m.put("cpuMax", cpuMax < 0 ? null : HostStalls.r3(cpuMax));
    m.put("cpuMean", cpuSamples == 0 ? null : HostStalls.r3(cpuSum / cpuSamples));
    m.put("loadMax", loadMax < 0 ? null : HostStalls.r3(loadMax));
    m.put("phoenixDevices", devices.size());
    m.put("phoenixSamples", samples);
    m.put("phoenixStatusAgeMaxMs", HostStalls.r1(ageMax * 1000));
    m.put("phoenixWatch", off == null ? "on" : off);
    HostStalls.Gap worst = null;
    for (HostStalls.Gap g : watch.gaps()) if (worst == null || g.ms() > worst.ms()) worst = g;
    m.put("phoenixLongest", worst == null ? null : HostStalls.r1(worst.ms()) + " ms at " + HostStalls.r3(worst.fromS())
        + " s: " + worst.detail());
    long en = enableUs.getAsLong();
    double gcMax = 0, gcTotal = 0;
    int gcN = 0;
    for (double[] p : gcPausesS(en < 0 ? 0 : en)) {
      if (p[1] < 0) continue; // before enable
      gcN++;
      gcTotal += (p[1] - p[0]) * 1000;
      gcMax = Math.max(gcMax, (p[1] - p[0]) * 1000);
    }
    m.put("gcPauses", gcN);
    m.put("gcMaxMs", HostStalls.r1(gcMax));
    m.put("gcTotalMs", HostStalls.r1(gcTotal));
    return m;
  }
}
