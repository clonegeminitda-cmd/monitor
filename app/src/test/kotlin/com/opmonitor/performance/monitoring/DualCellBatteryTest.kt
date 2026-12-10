package com.opmonitor.performance.monitoring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualCellBatteryTest {
    private fun feed(m: DualCellBatteryModel, currentRaw: Long, mv: Int, ccUahAt100: Long, plugged: Boolean = false, n: Int = 400) {
        var cc = ccUahAt100 * 80 / 100
        for (i in 0 until n) {
            val level = cc * 100.0 / ccUahAt100
            m.add(DualCellBatteryModel.Sample(i * 1_000_000_000L, currentRaw, mv, cc, level, plugged))
            // discharge: |I| µA-equivalent for 1 s
            cc -= Math.abs(currentRaw) / 3600
        }
    }

    @Test fun equivalentCellDomainUsesFactorOne() {
        val m = DualCellBatteryModel()
        feed(m, -900_000, 3900, 6_000_000) // 900 mA at 3.9 V, 6000 mAh counters
        val c = m.calibration()
        assertEquals(DualCellBatteryModel.Domain.EQUIVALENT_CELL, c.domain)
        assertEquals(1.0, c.factor, 0.0)
        assertEquals(DualCellBatteryModel.Confidence.VERIFIED, c.confidence)
        val p = m.powerW(DualCellBatteryModel.Sample(0, -900_000, 3900, null, null, false), c)!!
        assertEquals(3.51, p, 1e-9)
    }

    @Test fun cellVoltageWithPackCountersDoublesPower() {
        val m = DualCellBatteryModel()
        feed(m, -450_000, 3900, 3_000_000)
        val c = m.calibration()
        assertEquals(DualCellBatteryModel.Domain.MIXED_CELL_VOLTAGE_PACK_CURRENT, c.domain)
        assertEquals(2.0, c.factor, 0.0)
        assertEquals(3.51, m.powerW(DualCellBatteryModel.Sample(0, -450_000, 3900, null, null, false), c)!!, 1e-9)
    }

    @Test fun packVoltageUsesFactorOne() {
        val m = DualCellBatteryModel()
        feed(m, -450_000, 7800, 3_000_000)
        val c = m.calibration()
        assertEquals(DualCellBatteryModel.Domain.PACK, c.domain)
        assertEquals(1.0, c.factor, 0.0)
    }

    @Test fun positiveDischargeConventionAndMilliampsDetected() {
        val m = DualCellBatteryModel()
        feed(m, 900, 3900, 6_000_000) // OEM reporting +mA while discharging
        val c = m.calibration()
        assertEquals(false, c.currentUnitIsMicroAmp)
        assertEquals(false, c.dischargeIsNegative)
        assertEquals(3.51, m.powerW(DualCellBatteryModel.Sample(0, 900, 3900, null, null, false), c)!!, 1e-9)
    }

    @Test fun unsupportedCurrentGivesNoPower() {
        val m = DualCellBatteryModel()
        assertNull(m.powerW(DualCellBatteryModel.Sample(0, Long.MIN_VALUE, 3900, null, null, false)))
        assertNull(m.powerW(DualCellBatteryModel.Sample(0, Int.MIN_VALUE.toLong(), 3900, null, null, false)))
    }

    @Test fun unknownDomainIsUnverified() {
        val m = DualCellBatteryModel()
        feed(m, -900_000, 3900, 0, n = 10)
        assertEquals(DualCellBatteryModel.Confidence.UNVERIFIED, m.calibration().confidence)
    }
}
