package opm.build

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/**
 * A few kotlin-stdlib 1.9 methods (Comparator builders, Sequence.asStream) are compiled with
 * invokedynamic. dx copies that into the dex as invoke-custom with a LambdaMetafactory bootstrap,
 * which ART does not provide. The app never calls them ([BytecodeGuard] enforces that), but to
 * leave nothing for the verifier to trip over, their bodies are replaced with
 * `throw UnsupportedOperationException()` before dexing. Returns the rewritten methods.
 */
object IndyStripper {
    fun strip(dir: File): List<String> {
        val changed = ArrayList<String>()
        dir.walk().filter { it.isFile && it.name.endsWith(".class") }.forEach { f ->
            val bytes = f.readBytes()
            val targets = HashSet<String>()
            var cls = ""
            ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(v: Int, a: Int, name: String, s: String?, sup: String?, i: Array<out String>?) { cls = name }
                override fun visitMethod(a: Int, name: String, d: String, s: String?, e: Array<out String>?): MethodVisitor =
                    object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitInvokeDynamicInsn(n: String, desc: String, bsm: Handle, vararg args: Any?) { targets += name + d }
                    }
            }, ClassReader.SKIP_DEBUG)
            if (targets.isEmpty()) return@forEach
            val reader = ClassReader(bytes)
            val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
            reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
                override fun visitMethod(a: Int, name: String, d: String, s: String?, e: Array<out String>?): MethodVisitor? {
                    val mv = super.visitMethod(a, name, d, s, e)
                    if (name + d !in targets) return mv
                    mv.visitCode()
                    mv.visitTypeInsn(Opcodes.NEW, "java/lang/UnsupportedOperationException")
                    mv.visitInsn(Opcodes.DUP)
                    mv.visitLdcInsn("$cls.$name is not available in this build (invokedynamic)")
                    mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/UnsupportedOperationException", "<init>", "(Ljava/lang/String;)V", false)
                    mv.visitInsn(Opcodes.ATHROW)
                    mv.visitMaxs(0, 0)
                    mv.visitEnd()
                    changed += "$cls.$name$d"
                    return null
                }
            }, 0)
            f.writeBytes(writer.toByteArray())
        }
        return changed
    }
}
