package opm.build

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/**
 * dx (unlike D8) does not desugar invokedynamic, and ART cannot run LambdaMetafactory bootstraps.
 * This guard fails the build when app bytecode contains invokedynamic, or calls one of the few
 * kotlin-stdlib 1.9 functions whose own bodies use invokedynamic.
 */
object BytecodeGuard {
    private val forbiddenStdlib = setOf(
        "kotlin/comparisons/ComparisonsKt" to "compareBy",
        "kotlin/comparisons/ComparisonsKt" to "nullsFirst",
        "kotlin/comparisons/ComparisonsKt" to "nullsLast",
        "kotlin/comparisons/ComparisonsKt" to "then",
        "kotlin/comparisons/ComparisonsKt" to "thenDescending",
        "kotlin/streams/jdk8/StreamsKt" to "asStream",
    )

    fun check(classDirs: Collection<File>): List<String> {
        val problems = ArrayList<String>()
        classDirs.filter { it.exists() }.forEach { dir ->
            dir.walk().filter { it.isFile && it.name.endsWith(".class") }.forEach { f ->
                ClassReader(f.readBytes()).accept(object : ClassVisitor(Opcodes.ASM9) {
                    var cls = ""
                    override fun visit(v: Int, a: Int, name: String, s: String?, sup: String?, i: Array<out String>?) { cls = name }
                    override fun visitMethod(a: Int, name: String, d: String, s: String?, e: Array<out String>?): MethodVisitor =
                        object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitInvokeDynamicInsn(n: String, desc: String, bsm: Handle, vararg args: Any?) {
                                problems += "$cls.$name uses invokedynamic ($n via ${bsm.owner})"
                            }
                            override fun visitMethodInsn(op: Int, owner: String, mName: String, desc: String, itf: Boolean) {
                                if ((owner to mName) in forbiddenStdlib) problems += "$cls.$name calls $owner.$mName (indy inside stdlib)"
                            }
                        }
                }, ClassReader.SKIP_DEBUG)
            }
        }
        return problems
    }
}
