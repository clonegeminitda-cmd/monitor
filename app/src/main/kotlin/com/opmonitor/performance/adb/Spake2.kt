package com.opmonitor.performance.adb

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Edwards25519 group arithmetic (extended coordinates, BigInteger based).
 *
 * Speed is irrelevant here: SPAKE2 runs three scalar multiplications once per pairing.
 */
object Ed25519 {
    val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    val L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(inv(BigInteger.valueOf(121666))).mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

    class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    val BASE: Point = run {
        val y = BigInteger.valueOf(4).multiply(inv(BigInteger.valueOf(5))).mod(P)
        val x = recoverX(y, 0) ?: error("base point")
        Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun inv(a: BigInteger): BigInteger = a.modPow(P.subtract(BigInteger.valueOf(2)), P)

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        // x = u * v^3 * (u * v^7)^((p-5)/8)
        val v3 = v.modPow(BigInteger.valueOf(3), P)
        val v7 = v.modPow(BigInteger.valueOf(7), P)
        var x = u.multiply(v3).multiply(u.multiply(v7).mod(P).modPow(P.subtract(BigInteger.valueOf(5)).shiftRight(3), P)).mod(P)
        val vx2 = v.multiply(x).multiply(x).mod(P)
        if (vx2 != u) {
            if (vx2 == u.negate().mod(P)) x = x.multiply(SQRT_M1).mod(P) else return null
        }
        if (x.testBit(0) != (sign == 1)) x = P.subtract(x).mod(P)
        return x
    }

    fun add(a: Point, b: Point): Point {
        // add-2008-hwcd-3 for a = -1
        val aa = a.y.subtract(a.x).multiply(b.y.subtract(b.x)).mod(P)
        val bb = a.y.add(a.x).multiply(b.y.add(b.x)).mod(P)
        val cc = a.t.multiply(D2).multiply(b.t).mod(P)
        val dd = a.z.shiftLeft(1).multiply(b.z).mod(P)
        val e = bb.subtract(aa); val f = dd.subtract(cc); val g = dd.add(cc); val h = bb.add(aa)
        return Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    fun negate(a: Point) = Point(P.subtract(a.x).mod(P), a.y, a.z, P.subtract(a.t).mod(P))

    fun mul(k: BigInteger, p: Point): Point {
        require(k.signum() >= 0)
        var r = IDENTITY
        for (i in k.bitLength() - 1 downTo 0) {
            r = add(r, r)
            if (k.testBit(i)) r = add(r, p)
        }
        return r
    }

    fun encode(p: Point): ByteArray {
        val zi = inv(p.z)
        val x = p.x.multiply(zi).mod(P)
        val y = p.y.multiply(zi).mod(P)
        val out = toLe(y, 32)
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    /** Mirrors ref10 ge_frombytes_vartime: returns null if the encoding is not a curve point. */
    fun decode(b: ByteArray): Point? {
        require(b.size == 32)
        val sign = (b[31].toInt() ushr 7) and 1
        val yb = b.copyOf(); yb[31] = (yb[31].toInt() and 0x7f).toByte()
        val y = fromLe(yb).mod(P)
        val x = recoverX(y, sign) ?: return null
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    fun affine(p: Point): Pair<BigInteger, BigInteger> {
        val zi = inv(p.z)
        return p.x.multiply(zi).mod(P) to p.y.multiply(zi).mod(P)
    }

    fun fromLe(b: ByteArray): BigInteger = BigInteger(1, b.reversedArray())

    fun toLe(v: BigInteger, len: Int): ByteArray {
        val be = v.toByteArray()
        val out = ByteArray(len)
        for (i in be.indices) {
            val j = be.size - 1 - i
            if (i < len) out[i] = be[j]
        }
        return out
    }
}

/**
 * SPAKE2 over Edwards25519, byte-for-byte compatible with BoringSSL's spake25519
 * (crypto/curve25519/spake25519.cc), which adbd uses for "pair with pairing code".
 *
 * Including BoringSSL's "password scalar hack" (multiples of l are added so the password
 * scalar is a multiple of 8) and the length-prefixed SHA-512 transcript.
 */
class Spake2(
    private val isAlice: Boolean,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    random: SecureRandom = SecureRandom(),
    privateSeed: ByteArray? = null,
) {
    companion object {
        /** BoringSSL kSpakeM / kSpakeN (see spake25519.cc). */
        val M: Ed25519.Point = Ed25519.decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
        val N: Ed25519.Point = Ed25519.decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!

        fun hex(s: String) = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

        /** password_scalar computation, including the cofactor fix-up. */
        fun passwordScalar(passwordHash: ByteArray): BigInteger {
            var s = Ed25519.fromLe(passwordHash).mod(Ed25519.L)
            var order = Ed25519.L
            if (s.testBit(0)) s = s.add(order)
            order = order.shiftLeft(1)
            if (s.testBit(1)) s = s.add(order)
            order = order.shiftLeft(1)
            if (s.testBit(2)) s = s.add(order)
            check(s.and(BigInteger.valueOf(7)).signum() == 0)
            return s
        }
    }

    private lateinit var privateKey: BigInteger
    private lateinit var passwordHash: ByteArray
    private lateinit var pwScalar: BigInteger
    private lateinit var myMsg: ByteArray

    init {
        val seed = privateSeed ?: ByteArray(64).also { random.nextBytes(it) }
        require(seed.size == 64)
        // x25519_sc_reduce then left_shift_3 (multiply by the cofactor).
        privateKey = Ed25519.fromLe(seed).mod(Ed25519.L).shiftLeft(3)
    }

    fun generateMessage(password: ByteArray): ByteArray {
        val p = Ed25519.mul(privateKey, Ed25519.BASE)
        passwordHash = MessageDigest.getInstance("SHA-512").digest(password)
        pwScalar = passwordScalar(passwordHash)
        val mask = Ed25519.mul(pwScalar, if (isAlice) M else N)
        myMsg = Ed25519.encode(Ed25519.add(p, mask))
        return myMsg.copyOf()
    }

    /** Returns the 64-byte shared key, or null if the peer message is not a valid point. */
    fun processMessage(theirMsg: ByteArray): ByteArray? {
        if (theirMsg.size != 32) return null
        val qStar = Ed25519.decode(theirMsg) ?: return null
        val peersMask = Ed25519.mul(pwScalar, if (isAlice) N else M)
        val q = Ed25519.add(qStar, Ed25519.negate(peersMask))
        val dh = Ed25519.encode(Ed25519.mul(privateKey, q))
        val sha = MessageDigest.getInstance("SHA-512")
        fun upd(b: ByteArray) {
            val len = ByteArray(8); var l = b.size.toLong()
            for (i in 0 until 8) { len[i] = (l and 0xff).toByte(); l = l ushr 8 }
            sha.update(len); sha.update(b)
        }
        if (isAlice) { upd(myName); upd(theirName); upd(myMsg); upd(theirMsg) }
        else { upd(theirName); upd(myName); upd(theirMsg); upd(myMsg) }
        upd(dh)
        upd(passwordHash)
        return sha.digest()
    }
}
