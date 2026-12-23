/*
 * rbmk-sim - offline RBMK-1500 simulator kernel.
 * Copyright (C) 2026 Yang Sibo (ysb-discowave)
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.hbmzz.rbmk.sim;

/**
 * Plant-level thermal hydraulics: channel power split, loop flow, outlet
 * temperature, boiling margin, and the void fraction fed back to the core.
 *
 * <p>Not a subchannel code. Each loop sees 1/loops of the core; per-channel
 * deviations are statistical (a handful of representative channels), which is
 * the right fidelity for rod-worth and pump-trip demos, and the wrong one for
 * local DNB studies. Say so in the README when this graduates.</p>
 */
public final class ThermalHydraulics {

    /** Enthalpy rise per unit power at nominal flow, degC equivalent. */
    private static final double NOMINAL_DELTA_T = 50.0; // 235 -> ~285 at nominal

    private double outletTempC;
    private double boilingMargin;   // >0 subcooled, <0 boiling
    private double minFlowFraction; // worst loop flow / nominal

    public ThermalHydraulics() {
        this.outletTempC = 235.0;
        this.boilingMargin = 1.0;
        this.minFlowFraction = 1.0;
    }

    /**
     * One step. Flow comes from the pumps (pumpFraction 0..1), power from the
     * core. Void appears when boiling margin collapses; that void is the
     * positive feedback the RBMK is famous for.
     */
    public void step(SimConfig cfg, double powerFraction, double pumpFraction, double dt) {
        double flowPerLoop = cfg.loopFlowKgS * clamp(pumpFraction, 0.0, 1.2);
        // worst loop gets a deterministic -5% skew so min-flow monitoring has something to see
        double worstFlow = flowPerLoop * 0.95;

        // delta-T across core: Q = m cp dT  =>  dT = Q/(m cp)
        double totalPowerMw = cfg.powerMw * powerFraction;
        double perLoopMw = totalPowerMw / cfg.loops;
        double deltaT;
        if (worstFlow <= 1.0) {
            // flow collapse: temperature runs away, this is the CRDM/void scenario
            deltaT = NOMINAL_DELTA_T * 4.0;
        } else {
            // Q = m cp dT normalized to the plant's nominal point: at nominal
            // flow and full power the rise is NOMINAL_DELTA_T.
            double nominalPerLoopMw = cfg.powerMw / cfg.loops;
            deltaT = NOMINAL_DELTA_T * (perLoopMw / nominalPerLoopMw) * (flowPerLoop / cfg.loopFlowKgS);
            deltaT = clamp(deltaT, 0.0, 400.0);
        }
        outletTempC = cfg.inletTempC + deltaT;

        // boiling margin: saturation at 7 MPa is ~286C. Below that, subcooled.
        double satC = saturationTemp(cfg.pressureMpa);
        boilingMargin = (satC - outletTempC) / 30.0; // normalized: 1 = 30K subcooled

        // void fraction: once boiling, void grows with superheat and falls with flow
        double voidTarget;
        if (boilingMargin < 0.0) {
            voidTarget = clamp(-boilingMargin * 0.5 + 0.05, 0.0, 0.3);
        } else {
            voidTarget = 0.0;
        }
        // void relaxes over ~5 s (bubble transport)
        lastVoidFraction += (voidTarget - lastVoidFraction) * clamp(dt / 5.0, 0.0, 1.0);

        minFlowFraction = flowPerLoop / cfg.loopFlowKgS;
    }

    private double lastVoidFraction = 0.0;

    public double voidFraction() { return lastVoidFraction; }
    public double outletTempC() { return outletTempC; }
    public double boilingMargin() { return boilingMargin; }
    public double minFlowFraction() { return minFlowFraction; }

    /** Simplified saturation temperature curve for water, MPa -> degC. */
    private static double saturationTemp(double mpa) {
        // piecewise-linear through known points: 1->100, 5->264, 7->286, 10->311
        double[][] pts = {{1, 100}, {3, 233}, {5, 264}, {7, 286}, {10, 311}, {20, 366}};
        double p = clamp(mpa, 1.0, 20.0);
        for (int i = 1; i < pts.length; i++) {
            if (p <= pts[i][0]) {
                double t = (p - pts[i - 1][0]) / (pts[i][0] - pts[i - 1][0]);
                return pts[i - 1][1] + t * (pts[i][1] - pts[i - 1][1]);
            }
        }
        return 366.0;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}