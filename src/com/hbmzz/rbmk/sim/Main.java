/*
 * rbmk-sim - offline RBMK-1500 simulator kernel.
 * Copyright (C) 2026 Yang Sibo (ysb-discowave)
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.hbmzz.rbmk.sim;

import com.hbmzz.rbmk.RbmkTiming;

/**
 * Command-line front for the kernel. No game, no web server, no GUI - just
 * scenarios that prove the coupled model does something a reactor operator
 * would recognize.
 *
 * <p>Scenarios:</p>
 * <ul>
 *   <li>{@code steady}   - hold 50% power in AUTO for two minutes, print a table.</li>
 *   <li>{@code rodworth} - manual rod withdrawal, watch power and void respond.</li>
 *   <li>{@code pomber}   - the classic: pumps trip at power, flow collapses,
 *                        void grows, reactivity runs away. Ends in a trip via
 *                        RbmkTiming, the mod's own decision layer.</li>
 *   <li>{@code scram}    - full power, slam rods in, watch it settle.</li>
 * </ul>
 */
public final class Main {

    public static void main(String[] args) {
        String scenario = args.length > 0 ? args[0] : "steady";
        SimConfig cfg = SimConfig.prototype();
        System.out.printf("rbmk-sim prototype: %d channels, %d rods, %d loops, %.0f MW%n",
                cfg.channels, cfg.rods, cfg.loops, cfg.powerMw);
        fidelityBanner();

        switch (scenario) {
            case "steady":   steady(cfg); break;
            case "rodworth": rodWorth(cfg); break;
            case "pomber":   pomber(cfg); break;
            case "scram":    scram(cfg); break;
            case "scramvoid": scramVoid(cfg); break;
            case "runaway": runaway(cfg); break;
            default:
                System.err.println("unknown scenario: " + scenario);
                System.err.println("use: steady | rodworth | pomber | scram | scramvoid | runaway");
                System.exit(2);
        }
    }

    private static void header() {
        System.out.printf("%-8s %-8s %-8s %-8s %-8s %-8s %-7s %-7s %-8s %-8s %-8s %-5s%n",
                "t(s)", "P(MW)", "rod", "Tout(C)", "void", "margin", "Hz", "load", "P(MPa)", "turb", "adm", "shed");
    }

    private static void row(Simulator s) {
        System.out.printf("%-8.1f %-8.1f %-8.3f %-8.1f %-8.4f %-8.2f %-7.2f %-8.1f %-8.2f %-8.1f %-8.3f %-5s%n",
                s.elapsedSeconds(), s.powerMw(), s.rodPosition(), s.outletTempC(),
                s.voidFraction(), s.boilingMargin(), s.gridHz(), s.gridLoadMw(),
                s.pressureMpa(), s.turbineMw(), s.turbineAdmission(),
                s.loadShedActive() ? "SHED" : "-");
    }

    /** Print the honest model-fidelity banner once per run. */
    private static void fidelityBanner() {
        System.out.println("model fidelity: core/hydraulics/turbine+governor/island grid = functional models;");
        System.out.println("  chemical-volume (CVS) and feedwater = PLACEHOLDER (fixed leak, no make-up/");
        System.out.println("  letdown/volume-control-tank/boration). Primary circuit is NOT under full");
        System.out.println("  chemical-volume control. Island load = share * actual reactor MW (coupled).");
    }

    private static void steady(SimConfig cfg) {
        Simulator sim = new Simulator(cfg);
        sim.setMode(Simulator.Mode.AUTO);
        sim.setPowerSetpoint(0.5);
        sim.setLoadShare(1.0); // coupled: external demand = 100% of actual core power
        header();
        for (int i = 0; i < 2400; i++) { // 120 s
            sim.step();
            if (i % 400 == 0) row(sim);
        }
        row(sim);
        System.out.printf("%nsteady @50%%: P=%.0f MW, fuel=%.0f C, void=%.4f, margin=%.2f%n",
                sim.powerMw(), sim.fuelTempC(), sim.voidFraction(), sim.boilingMargin());
    }

    private static void rodWorth(SimConfig cfg) {
        Simulator sim = new Simulator(cfg);
        sim.setMode(Simulator.Mode.MANUAL);
        sim.setRodPosition(0.3);
        sim.setLoadShare(0.3); // external demand = 30% of actual core power
        header();
        for (int round = 0; round < 7; round++) {
            double target = 0.3 + round * 0.1;
            sim.setRodPosition(target);
            for (int i = 0; i < 600; i++) sim.step(); // 30 s per step
            row(sim);
        }
        System.out.printf("%nrod withdrawal sweep done; final void=%.4f, xenon=%.3f%n",
                sim.voidFraction(), sim.xenon());
    }

    private static void pomber(SimConfig cfg) {
        Simulator sim = new Simulator(cfg, 0.8);
        sim.setMode(Simulator.Mode.MANUAL);
        sim.setRodPosition(0.7);
        sim.setLoadShare(0.4); // external demand = 40% of actual core power
        for (int i = 0; i < 1200; i++) sim.step(); // settle at high power
        System.out.println("--- pumps trip ---");
        sim.setPumpDemand(0.0);
        header();
        boolean tripped = false;
        int tripTick = -1;
        // RbmkTiming.tripped wants per-element heat (degC) and steam demand
        // arrays; feed it the core's mean fuel temperature and the boiling
        // margin inverted into a demand signal.
        double[] heat = new double[] { 0.0 };
        int[] steam = new int[] { 0 };
        for (int i = 0; i < 3600; i++) { // 180 s
            sim.step();
            if (i % 200 == 0) row(sim);
            heat[0] = sim.fuelTempC();
            steam[0] = sim.boilingMargin() < 0.0 ? 100 : 0; // boiling = demand saturated
            boolean nowTripped = RbmkTiming.tripped(heat, steam, 100, RbmkTiming.HEAT_TRIP);
            if (nowTripped && !tripped) {
                tripped = true;
                tripTick = i;
                System.out.printf("%nTRIP at t=%.1f s: fuel=%.0f C >= %.0f C -> RbmkTiming trips, rods slam in%n",
                        sim.elapsedSeconds(), heat[0], RbmkTiming.HEAT_TRIP);
                sim.scram();
            }
            if (tripped && i > tripTick + 2400) break; // 120 s post-trip window
        }
        row(sim);
        System.out.printf("%npost-trip: P=%.0f MW, void=%.4f, margin=%.2f%n",
                sim.powerMw(), sim.voidFraction(), sim.boilingMargin());
    }

    private static void scram(SimConfig cfg) {
        // A. coupled convention: load = share * actual core MW. Post-scram
        //    both sides decay together, the island rides through at 50 Hz.
        Simulator coupled = new Simulator(cfg, 0.9);
        coupled.setMode(Simulator.Mode.AUTO);
        coupled.setPowerSetpoint(0.9);
        coupled.setLoadShare(0.85); // balanced at start; load follows the core down
        for (int i = 0; i < 2400; i++) coupled.step();
        System.out.println("--- SCRAM (coupled load: share x actual core MW) ---");
        header();
        coupled.scram();
        for (int i = 0; i < 2400; i++) {
            coupled.step();
            if (i % 400 == 0) row(coupled);
        }
        row(coupled);
        System.out.printf("%npost-scram: P=%.0f MW, xenon=%.3f (poisoning builds after trip)%n",
                coupled.powerMw(), coupled.xenon());

        // B. same upset, but the island demand is FIXED in MW (share decoupled
        //    and frozen at 0.85 of rated). Now the turbine really cannot cover
        //    the stranded demand as the core collapses: frequency must fall
        //    below 47.5 Hz and the UFLS relay must latch a shed.
        Simulator fixed = new Simulator(cfg, 0.9);
        fixed.setMode(Simulator.Mode.AUTO);
        fixed.setPowerSetpoint(0.9);
        fixed.setLoadShare(0.85);
        fixed.setGridLoadCoupled(false);
        fixed.setGridLoadMw(cfg.powerMw * 0.85); // stranded demand, ~2720 MW
        // The warm-up ramp itself is a ~1.2 GW deficit the governor cannot
        // cover, so UFLS fires before SCRAM and latches the demand down to
        // surviving generation. Restore demand back to the stranded level
        // (as an operator would after checking the island) so the SCRAM
        // upset is the one that gets measured.
        for (int i = 0; i < 2400; i++) fixed.step();
        System.out.printf("warm-up: UFLS latched the demand down to %.0f MW, shed=%b%n",
                fixed.gridLoadMw(), fixed.loadShedActive());
        fixed.restoreGridLoad(cfg.powerMw * 0.85);
        System.out.printf("operator restores demand to %.0f MW (latch cleared)%n", cfg.powerMw * 0.85);
        System.out.printf("%n--- SCRAM (fixed load: %.0f MW stranded, UFLS must latch) ---%n",
                cfg.powerMw * 0.85);
        // dump the settle phase too: pre-scram balance can already trip UFLS
        header();
        row(fixed);
        header();
        fixed.scram();
        double minHz = Double.MAX_VALUE;
        int shedTick = -1;
        for (int i = 0; i < 2400; i++) {
            fixed.step();
            minHz = Math.min(minHz, fixed.gridHz());
            if (shedTick < 0 && fixed.loadShedActive()) shedTick = i;
            if (i % 400 == 0) row(fixed);
        }
        row(fixed);
        System.out.printf("%npost-scram fixed-load: P=%.0f MW, minHz=%.2f, shed latched at t=%.1f s (%s)%n",
                fixed.powerMw(), minHz,
                shedTick < 0 ? -1.0 : shedTick * 0.05,
                fixed.loadShedActive() ? "YES - stays latched, no auto-release" : "never fired - BUG");
    }

    /**
     * scramvoid: the guard-collision scenario (1.0.2). Run the core hot and
     * Boiling so a large void inventory is sitting in the circuit, then slam
     * the rods in. The positive-feedback path must NOT resurrect the chain
     * reaction: power decays monotonically to decay heat while the void
     * drains away.
     *
     * <p>This is the only scenario that walks through the >0.3-power guard
     * in ReactorCore.step() under stress. If someone deletes or loosens that
     * guard, the void re-insertion drives power back up and the in-kernel
     * assertion (or this scenario's monotonicity check below) fires.</p>
     */
    private static void scramVoid(SimConfig cfg) {
        Simulator sim = new Simulator(cfg, 0.9);
        sim.setMode(Simulator.Mode.MANUAL);
        sim.setRodPosition(0.85);          // hot core, big margin to saturation
        sim.setLoadShare(0.9);
        for (int i = 0; i < 1200; i++) sim.step(); // 60 s: settle hot at full flow
        System.out.println("--- pump trip (flow collapse): build the void inventory ---");
        sim.setPumpDemand(0.0);            // worstFlow < 1 kg/s -> runaway deltaT -> boiling
        int voidTick = -1;
        for (int i = 0; i < 2400; i++) {   // up to 120 s of boiling
            sim.step();
            if (voidTick < 0 && sim.voidFraction() >= 0.15) {
                voidTick = i;
                System.out.printf("void inventory reached %.4f at t=%.1f s%n",
                        sim.voidFraction(), sim.elapsedSeconds());
                break;
            }
        }
        if (voidTick < 0) {
            System.out.println("WARNING: void did not reach 0.15 within window; "
                    + "scenario still valid but weaker.");
        }
        System.out.printf("pre-scram: P=%.0f MW, void=%.4f, margin=%.2f, outlet=%.1f C%n",
                sim.powerMw(), sim.voidFraction(), sim.boilingMargin(), sim.outletTempC());
        if (sim.voidFraction() < 0.05) {
            System.out.println("WARNING: void inventory too small for a meaningful collision; "
                    + "scenario still valid but weaker.");
        }
        System.out.println("--- SCRAM with void inventory in the circuit ---");
        header();
        sim.scram();
        double maxRise = 0.0;
        double peakP = 0.0;
        for (int i = 0; i < 2400; i++) {   // 120 s post-scram
            double pBefore = sim.powerFraction();
            sim.step();
            double pAfter = sim.powerFraction();
            if (pAfter > pBefore) maxRise = Math.max(maxRise, pAfter - pBefore);
            peakP = Math.max(peakP, sim.powerMw());
            if (i % 400 == 0) row(sim);
        }
        row(sim);
        System.out.printf("%npost-scram+void: P=%.0f MW (decay heat), peak P after scram=%.0f MW, "
                + "max per-tick rise=%.2e, final void=%.4f, margin=%.2f%n",
                sim.powerMw(), peakP, maxRise, sim.voidFraction(), sim.boilingMargin());
        if (maxRise > 1e-9) {
            System.out.println("RESULT: FAIL - power rose after scram; the scram-branch guard "
                    + "was bypassed (void positive feedback leaked in).");
            System.exit(1);
        }
        System.out.println("RESULT: PASS - scram stayed scram under void stress; "
                + "decay-heat-only branch held, no chain-reaction resurrection.");
    }

    /**
     * runaway: the gate-collision scenario (1.0.3). This is the ONLY scenario
     * that lands the reactor in the >0.3-power running branch with a live void
     * inventory, so the gate in ReactorCore.step() is genuinely exercised.
     *
     * <p><b>What the gate is holding back.</b> The gate
     * {@code target = max(target, 0.4 + 2*void)} is not a guard - it is a
     * void-feedback amplifier. It keeps pushing power up as void grows, so
     * with it in place a pump trip turns into a full runaway; delete it and
     * the same reactor parks at roughly a third power instead.</p>
     *
     * <p>Working point: rod 0.28 holds power at ~0.40 (just above the 0.3
     * threshold). Pump trip collapses flow, void builds toward its 0.30 cap.
     * The gate then drives power up. If the gate is deleted, equilibrium
     * power falls back to ~0.35 and the runaway never happens - the scenario's
     * assertion turns red.</p>
     *
     * <p>Assertion: with the gate in place, power must reach >= 0.55 within
     * the window. That number is only reachable because the gate keeps
     * pushing target up as void grows; without it the reactor parks at ~0.35.</p>
     *
     * <p>Working-point map (measured on the isolated copy, 60 s settle at
     * full flow then 120 s post-trip, gate deleted vs gate in place):</p>
     * <pre>
     *   rod 0.245-0.252  parked 0.287-0.299, delta 0.0000 - BELOW the gate,
     *                     the gate is never reached, the scenario is blind here
     *   rod 0.253        0.3006 -> 0.9987, delta 0.6981 - the cliff
     *   rod 0.28         0.3479 -> 1.0000, delta 0.6521 - chosen working point
     *   rod 0.34         0.4406 -> 1.0000, delta 0.5594 - still clearly separated
     * </pre>
     * <p>0.28 sits 0.028 of rod above the cliff and inside the flat part of
     * the equilibrium curve (P = 0.4000 for rod 0.27-0.31), so the window is
     * not balanced on an edge. The 0.55 assertion splits the measured band
     * [0.3479, 1.0000) with 0.20 of headroom on the red side and 0.45 on the
     * green side; no other threshold in that band is wider.</p>
     *
     * <p>Sensitivity sweep (four rods around the working point, gate-on vs
     * gate-off, post-trip final power):</p>
     * <pre>
     *   rod 0.26  0.3128 -> 1.0000   (delta 0.6872)
     *   rod 0.28  0.3479 -> 1.0000   (delta 0.6521)
     *   rod 0.30  0.3836 -> 1.0000   (delta 0.6164)
     *   rod 0.32  0.4199 -> 1.0000   (delta 0.5801)
     * </pre>
     * <p>Every one of them still separates by more than 0.58, so the gate is
     * load-bearing across the whole flat region, not a single lucky point.</p>
     */
    private static void runaway(SimConfig cfg) {
        Simulator sim = new Simulator(cfg, 0.2);
        sim.setMode(Simulator.Mode.MANUAL);
        sim.setRodPosition(0.28);          // hold power just above the 0.3 threshold
        sim.setLoadShare(0.3);
        for (int i = 0; i < 1200; i++) sim.step(); // 60 s settle
        System.out.printf("settled: P=%.0f MW, void=%.4f, margin=%.2f%n",
                sim.powerMw(), sim.voidFraction(), sim.boilingMargin());
        System.out.println("--- pump trip (flow collapse): build void under the gate ---");
        sim.setPumpDemand(0.0);
        header();
        double peakP = 0.0;
        for (int i = 0; i < 2400; i++) {   // 120 s post-trip
            sim.step();
            peakP = Math.max(peakP, sim.powerMw());
            if (i % 400 == 0) row(sim);
        }
        row(sim);
        System.out.printf("%npost-trip+void: P=%.0f MW, peak P=%.0f MW, final void=%.4f, margin=%.2f%n",
                sim.powerMw(), peakP, sim.voidFraction(), sim.boilingMargin());
        double finalP = sim.powerFraction();
        if (finalP < 0.55) {
            System.out.println("RESULT: FAIL - power never reached 0.55; the >0.3 gate "
                    + "was not driving the runaway (deleted, or working point off).");
            System.out.println("REVERSE CONTROL: expected red when the gate is deleted - "
                    + "rod 0.253 falls from 0.9987 to 0.3006, rod 0.28 from 1.0000 to "
                    + "0.3479; the gate is what was holding the power up.");
            System.exit(1);
        }
        System.out.println("RESULT: PASS - the >0.3 gate genuinely pushed power up under "
                + "void stress; gate present, runaway observable.");
    }
}