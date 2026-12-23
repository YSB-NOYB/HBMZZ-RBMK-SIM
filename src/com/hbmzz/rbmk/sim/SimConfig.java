/*
 * rbmk-sim - offline RBMK-1500 simulator kernel.
 * Copyright (C) 2026 Yang Sibo (ysb-discowave)
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 * See the HBMZZ repository root for the full license text.
 */

package com.hbmzz.rbmk.sim;

/**
 * Reactor geometry and operating parameters.
 *
 * <p>Everything a real RBMK-1500 has that the sim needs to know about lives
 * here, and nothing is hard-coded in the physics: the channel count, the rod
 * count, the loop count are all fields. Point this at 1661/211/4 and you have
 * the real plant; point it at 1314/221/4 and you have the prototype HBMZZ
 * asked for. Defaults are the prototype numbers.</p>
 */
public final class SimConfig {

    // ---- geometry -------------------------------------------------------

    /** Number of fuel/coolant channels. Real RBMK-1500: 1661. Prototype: 1314. */
    public final int channels;

    /** Number of control rod channels (AZ-5). Real: 211. Prototype: 221. */
    public final int rods;

    /** Primary loops (each with one main circulation pump). Real: 4. */
    public final int loops;

    /** Thermal power at 100% rod lift / full flow, in MW. Real: 3200. */
    public final double powerMw;

    /** One channel's share of thermal power, MW. */
    public final double channelPowerMw;

    // ---- coolant (one-loop lumped model) ---------------------------------

    /** Coolant mass flow per loop at 100% pump speed, kg/s. */
    public final double loopFlowKgS;

    /** Inlet temperature after the heat exchangers, degC. */
    public final double inletTempC;

    /** Reference coolant pressure, MPa. Real RBMK sits around 7.0. */
    public final double pressureMpa;

    /** Specific heat of the lumped coolant, kJ/(kg K). Water-ish, T < 150C. */
    public final double coolantCp;

    // ---- control ---------------------------------------------------------

    /** Rod position (0 = fully in, 1 = fully out) update per tick, fraction. */
    public final double rodSpeedPerTick;

    /** Automatic power controller gain: fraction error -> rod position change per second. */
    public final double autoGain;

    /** Grid frequency in Hz; the island grid sags when generation mismatches load. */
    public final double gridHz;

    public SimConfig(int channels, int rods, int loops, double powerMw,
                     double loopFlowKgS, double inletTempC, double pressureMpa) {
        if (channels <= 0 || rods <= 0 || rods > channels || loops <= 0) {
            throw new IllegalArgumentException("bad geometry: " + channels + "/" + rods + "/" + loops);
        }
        this.channels = channels;
        this.rods = rods;
        this.loops = loops;
        this.powerMw = powerMw;
        this.channelPowerMw = powerMw / channels;
        this.loopFlowKgS = loopFlowKgS;
        this.inletTempC = inletTempC;
        this.pressureMpa = pressureMpa;
        this.coolantCp = 4.3;
        this.rodSpeedPerTick = 1.0 / (20 * 12); // full stroke ~ 12 s at 20 tps... conservative
        this.autoGain = 0.15;
        this.gridHz = 50.0;
    }

    /** The prototype configuration HBMZZ asked for: 1314 channels, 221 rods. */
    public static SimConfig prototype() {
        return new SimConfig(1314, 221, 4, 3200.0, 1400.0, 235.0, 7.0);
    }

    /** Real RBMK-1500 numbers, for when the prototype proves out. */
    public static SimConfig real1500() {
        return new SimConfig(1661, 211, 4, 3200.0, 1450.0, 237.0, 7.0);
    }
}