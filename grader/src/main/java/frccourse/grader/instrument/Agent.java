package frccourse.grader.instrument;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The call-counting Java agent ({@code -javaagent:<grader jar>}, Premain-Class in its manifest).
 * It adds one static call at the start of Phoenix 6's {@code BaseStatusSignal.refreshAll},
 * {@code BaseStatusSignal.waitForAll} and {@code StatusSignal.refresh}, so the grader can count
 * how the student's code reads its signals ("one refreshAll per loop", plan 08 §4) without timing
 * anything. And in AdvantageKit's {@code Logger.periodicBeforeUser()} it routes the end-of-replay
 * {@code System.exit} to {@link ReplayEnd#exit(int)} (replay mode, grader/README.md). At the end of
 * Phoenix's {@code ParentDevice} constructors it registers the new device with {@link
 * PhoenixDevices} (host-stall detection, {@code PhoenixWatch}). Nothing else is changed, except
 * with {@code -Dcourse.failConfigApply} (see {@link ConfigFaults}) and with {@code
 * -Dcourse.steppedDrive=true} (the fidelity harness's forced-stepped runs only): the given swerve
 * IO's methods ({@code ModuleIOTalonFX}, {@code GyroIOPigeon2}) first ask {@code
 * frccourse.grader.sim.SteppedDrive}, which serves them from the stepped world.
 */
public final class Agent {
  private Agent() {}

  static final String COUNTER = "frccourse/grader/instrument/CallCounter";
  static final boolean STEPPED_DRIVE = Boolean.getBoolean("course.steppedDrive");
  static final String MODULE_IO = "frc/robot/subsystems/drive/ModuleIOTalonFX";
  static final String GYRO_IO = "frc/robot/subsystems/drive/GyroIOPigeon2";
  static final java.util.Set<String> MODULE_METHODS =
      java.util.Set.of("updateInputs", "setDriveOpenLoop", "setTurnOpenLoop", "setDriveVelocity", "setTurnPosition");

  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new Transformer());
    CallCounter.agentLoaded = true;
  }

  static final class Transformer implements ClassFileTransformer {
    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> cls,
        ProtectionDomain pd, byte[] bytes) {
      if ("org/littletonrobotics/junction/Logger".equals(name)) {
        return replayExit(name, bytes);
      }
      if ("com/ctre/phoenix6/configs/TalonFXConfigurator".equals(name)) {
        byte[] b = configFault(name, bytes);
        byte[] timed = configWindows(name, b != null ? b : bytes);
        return timed != null ? timed : b;
      }
      if ("com/ctre/phoenix6/hardware/ParentDevice".equals(name)) {
        return registerDevices(name, bytes);
      }
      if (STEPPED_DRIVE && (MODULE_IO.equals(name) || GYRO_IO.equals(name))) {
        return steppedDrive(name, bytes);
      }
      if (!"com/ctre/phoenix6/BaseStatusSignal".equals(name) && !"com/ctre/phoenix6/StatusSignal".equals(name)) {
        return null;
      }
      try {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
          @Override
          public MethodVisitor visitMethod(int access, String m, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, m, desc, sig, ex);
            String hook = switch (m) {
              case "refreshAll", "waitForAll" -> "refreshAll";
              case "refresh" -> "refresh";
              default -> null;
            };
            if (hook == null || (access & Opcodes.ACC_ABSTRACT) != 0) return mv;
            String h = hook;
            return new MethodVisitor(Opcodes.ASM9, mv) {
              @Override
              public void visitCode() {
                super.visitCode();
                super.visitMethodInsn(Opcodes.INVOKESTATIC, COUNTER, h, "()V", false);
              }
            };
          }
        }, 0);
        return w.toByteArray();
      } catch (Throwable t) {
        System.err.println("[course] instrumentation of " + name + " failed: " + t);
        return null;
      }
    }

    /**
     * TalonFXConfigurator.apply(TalonFXConfiguration...): at the start, {@code if
     * (ConfigFaults.failNow()) return ConfigFaults.failure();} (an injected lost config, 1.4).
     */
    static byte[] configFault(String name, byte[] bytes) {
      try {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
          @Override
          public MethodVisitor visitMethod(int access, String m, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, m, desc, sig, ex);
            if (!m.equals("apply") || (access & Opcodes.ACC_STATIC) != 0
                || !desc.startsWith("(Lcom/ctre/phoenix6/configs/TalonFXConfiguration;")
                || !desc.endsWith(")Lcom/ctre/phoenix6/StatusCode;")) {
              return mv;
            }
            return new MethodVisitor(Opcodes.ASM9, mv) {
              @Override
              public void visitCode() {
                super.visitCode();
                String cf = "frccourse/grader/instrument/ConfigFaults";
                org.objectweb.asm.Label go = new org.objectweb.asm.Label();
                super.visitMethodInsn(Opcodes.INVOKESTATIC, cf, "failNow", "()Z", false);
                super.visitJumpInsn(Opcodes.IFEQ, go);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, cf, "failure", "()Lcom/ctre/phoenix6/StatusCode;", false);
                super.visitInsn(Opcodes.ARETURN);
                super.visitLabel(go);
                super.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
              }
            };
          }
        }, 0);
        return w.toByteArray();
      } catch (Throwable t) {
        System.err.println("[course] instrumentation of " + name + " failed: " + t);
        return null;
      }
    }

    /** TalonFXConfigurator.apply/refresh: ConfigCalls.enter() first, ConfigCalls.exit() before each return. */
    static byte[] configWindows(String name, byte[] bytes) {
      try {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
          @Override
          public MethodVisitor visitMethod(int access, String m, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, m, desc, sig, ex);
            if (!(m.equals("apply") || m.equals("refresh")) || (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) != 0) {
              return mv;
            }
            String cc = "frccourse/grader/instrument/ConfigCalls";
            return new MethodVisitor(Opcodes.ASM9, mv) {
              @Override
              public void visitCode() {
                super.visitCode();
                super.visitMethodInsn(Opcodes.INVOKESTATIC, cc, "enter", "()V", false);
              }

              @Override
              public void visitInsn(int op) {
                if ((op >= Opcodes.IRETURN && op <= Opcodes.RETURN) || op == Opcodes.ATHROW) {
                  super.visitMethodInsn(Opcodes.INVOKESTATIC, cc, "exit", "()V", false);
                }
                super.visitInsn(op);
              }
            };
          }
        }, 0);
        return w.toByteArray();
      } catch (Throwable t) {
        System.err.println("[course] instrumentation of " + name + " failed: " + t);
        return null;
      }
    }

    /** ParentDevice.<init>: before each return, PhoenixDevices.created(this). */
    static byte[] registerDevices(String name, byte[] bytes) {
      try {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
          @Override
          public MethodVisitor visitMethod(int access, String m, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, m, desc, sig, ex);
            if (!m.equals("<init>")) return mv;
            return new MethodVisitor(Opcodes.ASM9, mv) {
              @Override
              public void visitInsn(int op) {
                if (op == Opcodes.RETURN) {
                  super.visitVarInsn(Opcodes.ALOAD, 0);
                  super.visitMethodInsn(Opcodes.INVOKESTATIC, "frccourse/grader/instrument/PhoenixDevices", "created",
                      "(Ljava/lang/Object;)V", false);
                }
                super.visitInsn(op);
              }
            };
          }
        }, 0);
        return w.toByteArray();
      } catch (Throwable t) {
        System.err.println("[course] instrumentation of " + name + " failed: " + t);
        return null;
      }
    }

    /**
     * Forced stepped (the fidelity harness): ModuleIOTalonFX's constructor ends with {@code
     * SteppedDrive.module(this, constants)}; its IO methods and GyroIOPigeon2.updateInputs start
     * with {@code if (SteppedDrive.handle(this, name, arg)) return;} (a double argument boxed).
     */
    static byte[] steppedDrive(String name, byte[] bytes) {
      String sd = "frccourse/grader/sim/SteppedDrive";
      boolean module = name.equals(MODULE_IO);
      try {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
          @Override
          public MethodVisitor visitMethod(int access, String m, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, m, desc, sig, ex);
            if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) != 0) return mv;
            if (module && m.equals("<init>")) {
              return new MethodVisitor(Opcodes.ASM9, mv) {
                @Override
                public void visitInsn(int op) {
                  if (op == Opcodes.RETURN) {
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitVarInsn(Opcodes.ALOAD, 1);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, sd, "module", "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                  }
                  super.visitInsn(op);
                }
              };
            }
            String key;
            if (module && MODULE_METHODS.contains(m)) key = m;
            else if (!module && m.equals("updateInputs")) key = "gyro";
            else return mv;
            if (!desc.endsWith(")V") || org.objectweb.asm.Type.getArgumentTypes(desc).length != 1) return mv;
            boolean dbl = org.objectweb.asm.Type.getArgumentTypes(desc)[0].getSort() == org.objectweb.asm.Type.DOUBLE;
            String k = key;
            return new MethodVisitor(Opcodes.ASM9, mv) {
              @Override
              public void visitCode() {
                super.visitCode();
                org.objectweb.asm.Label go = new org.objectweb.asm.Label();
                super.visitVarInsn(Opcodes.ALOAD, 0);
                super.visitLdcInsn(k);
                if (dbl) {
                  super.visitVarInsn(Opcodes.DLOAD, 1);
                  super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Double", "valueOf", "(D)Ljava/lang/Double;", false);
                } else {
                  super.visitVarInsn(Opcodes.ALOAD, 1);
                }
                super.visitMethodInsn(Opcodes.INVOKESTATIC, sd, "handle",
                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)Z", false);
                super.visitJumpInsn(Opcodes.IFEQ, go);
                super.visitInsn(Opcodes.RETURN);
                super.visitLabel(go);
                super.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
              }
            };
          }
        }, 0);
        return w.toByteArray();
      } catch (Throwable t) {
        System.err.println("[course] instrumentation of " + name + " failed: " + t);
        return null;
      }
    }

    static byte[] replayExit(String name, byte[] bytes) {
      try {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
          @Override
          public MethodVisitor visitMethod(int access, String m, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, m, desc, sig, ex);
            if (!m.equals("periodicBeforeUser")) return mv;
            return new MethodVisitor(Opcodes.ASM9, mv) {
              @Override
              public void visitMethodInsn(int op, String owner, String mn, String d, boolean itf) {
                if (op == Opcodes.INVOKESTATIC && owner.equals("java/lang/System") && mn.equals("exit")) {
                  super.visitMethodInsn(op, "frccourse/grader/instrument/ReplayEnd", "exit", d, false);
                } else {
                  super.visitMethodInsn(op, owner, mn, d, itf);
                }
              }
            };
          }
        }, 0);
        return w.toByteArray();
      } catch (Throwable t) {
        System.err.println("[course] instrumentation of " + name + " failed: " + t);
        return null;
      }
    }
  }
}
