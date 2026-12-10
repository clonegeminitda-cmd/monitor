package com.opmonitor.performance.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest

class Spake2Test {
    private fun hex(s: String) = Spake2.hex(s)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    @Test fun ed25519PublicKeyMatchesRfc8032Vector1() {
        // RFC 8032 section 7.1, TEST 1
        val sk = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val h = MessageDigest.getInstance("SHA-512").digest(sk).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte(); h[31] = (h[31].toInt() and 127 or 64).toByte()
        val pub = Ed25519.encode(Ed25519.mul(Ed25519.fromLe(h), Ed25519.BASE))
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", pub.hex())
    }

    @Test fun pointsMAndNMatchBoringSslConstants() {
        val (mx, my) = Ed25519.affine(Spake2.M)
        assertEquals(BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"), mx)
        assertEquals(BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114"), my)
        val (nx, ny) = Ed25519.affine(Spake2.N)
        assertEquals(BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"), nx)
        assertEquals(BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000"), ny)
    }

    @Test fun scalarMultMatchesBoringSslPrecompTables() {
        // Entries 1 and 3 of kSpakeMSmallPrecomp / kSpakeNSmallPrecomp: k*P as x||y little-endian,
        // with k = 1 and k = 1 + 2^64 (table layout from spake25519.cc).
        fun xy(k: BigInteger, p: Ed25519.Point): String {
            val (x, y) = Ed25519.affine(Ed25519.mul(k, p))
            return (Ed25519.toLe(x, 32) + Ed25519.toLe(y, 32)).hex()
        }
        val k3 = BigInteger.ONE.add(BigInteger.ONE.shiftLeft(64))
        assertEquals("c8a663c597f1ee40ab6242ee256f326c752ca7d3bd323b1e119cbd04a9786f455ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e", xy(BigInteger.ONE, Spake2.M))
        assertEquals("ce6c29aa2b31c2387b6bee880bbacea8ca19601b16f1251ecf63661ebb63eb7dcad2b4235a016f05d1dc417375c0fd309152689645b366013b53893c69bc6c69", xy(k3, Spake2.M))
        assertEquals("201bc5b343177110441e73b3ae3fbf9ff544c8138fd101c28a1a6dea4d005d6e10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778", xy(BigInteger.ONE, Spake2.N))
        assertEquals("46a7179d6d8445be7f95d234cd8995c0f0d3df6e104ae37bce7f4027c72bab660359b47bc7c7f0399a3335bfcc2ff32e689d535c8852e37790a12785c5747f23", xy(k3, Spake2.N))
    }

    @Test fun passwordScalarIsMultipleOfEightAndCongruentModL() {
        repeat(50) { i ->
            val h = MessageDigest.getInstance("SHA-512").digest("pw$i".toByteArray())
            val s = Spake2.passwordScalar(h)
            assertEquals(0, s.mod(BigInteger.valueOf(8)).toInt())
            assertEquals(Ed25519.fromLe(h).mod(Ed25519.L), s.mod(Ed25519.L))
            assert(s.bitLength() <= 256)
        }
    }

    @Test fun aliceAndBobAgreeWithSamePassword() {
        val a = PairingAuth("123456".toByteArray() + ByteArray(64) { 7 }, isClient = true)
        val b = PairingAuth("123456".toByteArray() + ByteArray(64) { 7 }, isClient = false)
        assert(a.initCipher(b.message)); assert(b.initCipher(a.message))
        val msg = ByteArray(8192) { (it % 251).toByte() }
        val c1 = a.encrypt(msg)
        assertEquals(8192 + 16, c1.size)
        assertArrayEquals(msg, b.decrypt(c1))
        val c2 = b.encrypt(msg)
        assertArrayEquals(msg, a.decrypt(c2))
        // sequence numbers advance per direction
        val c3 = a.encrypt(msg)
        assertFalse(c1.contentEquals(c3))
        assertArrayEquals(msg, b.decrypt(c3))
    }

    @Test fun wrongPasswordFailsAuthentication() {
        val a = PairingAuth("123456".toByteArray(), isClient = true)
        val b = PairingAuth("654321".toByteArray(), isClient = false)
        assert(a.initCipher(b.message)); assert(b.initCipher(a.message))
        assertNull(b.decrypt(a.encrypt(ByteArray(64))))
    }

    @Test fun deterministicSeedGivesDeterministicMessage() {
        val seed = ByteArray(64) { it.toByte() }
        val m1 = PairingAuth("000000".toByteArray(), true, seed).message
        val m2 = PairingAuth("000000".toByteArray(), true, seed).message
        assertArrayEquals(m1, m2)
        assertNotNull(Ed25519.decode(m1))
    }

    @Test fun hkdfMatchesRfc5869Case1() {
        val okm = PairingAuth.hkdfSha256(
            hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("000102030405060708090a0b0c"),
            hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.hex())
    }

    @Test fun invalidPointRejected() {
        val a = PairingAuth("1".toByteArray())
        // y = 2 is not on the curve
        val bad = ByteArray(32); bad[0] = 2
        assertFalse(a.initCipher(bad))
    }
}
