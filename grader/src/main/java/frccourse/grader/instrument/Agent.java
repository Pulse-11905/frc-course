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
 * anything. Nothing else is changed.
 */
public final class Agent {
  private Agent() {}

  static final String COUNTER = "frccourse/grader/instrument/CallCounter";

  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new Transformer());
    CallCounter.agentLoaded = true;
  }

  static final class Transformer implements ClassFileTransformer {
    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> cls,
        ProtectionDomain pd, byte[] bytes) {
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
  }
}
