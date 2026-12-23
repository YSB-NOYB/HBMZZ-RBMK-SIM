/*
 * rbmk-sim - offline RBMK-1500 simulator kernel.
 * Copyright (C) 2026 Yang Sibo (ysb-discowave)
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.hbmzz.rbmk.sim;

/**
 * Balance-of-plant: main circulation pumps, steam turbine, condensate/
 * feedwater (the "chemical volume" role of the makeup pumps), and the island
 * grid.
 *
 * <p>MODEL FIDELITY - what is real here and what is not:</p>
 * <ul>
 *   <li>Main pumps: functional reduced-order model. Speed demand 0..1 with
 *       motor inertia (PUMP_RAMP). No hydraulic curve, no coastdown curve.</li>
 *   <li>Turbine + governor: functional. Admission valve = operator base +
 *       governor integral trim chasing 50 Hz on the island grid. This is the
 *       piece that fixes the old "stuck at 47.5 Hz" bug: a fixed 0.5
 *       admission could never match an island load, so frequency slammed
 *       into protection and load-shed held it at the boundary forever.</li>
 *   <li>Grid: crude single-machine swing equation, fixed inertia constant,
 *       plus under/over-frequency load shedding. Functional, not accurate.</li>
 *   <li>Chemical-volume / feedwater (化容): PLACEHOLDER ONLY. A fixed leak
 *       drains loop volume into pressure; that is all. There is NO
 *       make-up (上充) flow, NO letdown (下泄), NO volume-control tank
 *       level control, NO boration. Pressure is open-loop and can only
 *       drift down. Do NOT tell anyone the primary circuit is under
 *       full chemical-volume control until this block is replaced.</li>
 *   <li>Aux pumps (辅泵): MINIMAL CONTROL INTERFACE ONLY (zz-core v1).
 *       setAuxPumpDemand/auxPumpSpeedActual give command + motor-inertia
 *       feedback for start/stop and lamps in the control room. The actual
 *       speed feeds NOTHING in the physics: steam output, loop volume and
 *       pressure are unchanged by it. Feedwater/level stays the CVS
 *       placeholder above. Do NOT tell anyone the loop is under feedwater
 *       control - the aux pump is a lamp with inertia, not a thermal
 *       contribution.</li>
 * </ul>
 */
public final class PlantSystems {

    private double pumpSpeed = 1.0;        // commanded
    private double pumpSpeedActual = 1.0;  // with motor inertia
    private double auxPumpSpeed = 1.0;        // commanded (aux pumps, zz-core v1)
    private double auxPumpSpeedActual = 1.0;  // with motor inertia; feeds no physics
    private double admissionTrim = 0.0;    // governor integral trim, added to base
    private double admissionActual = 0.5;  // valve position with servo lag
    private double islandFreqHz = 50.0;    // true grid frequency, unclamped
    private boolean shedLatched = false;   // load shed stays until operator restores

    // Island load convention (decision 2026-12-23): in COUPLED mode the
    // external demand tracks the reactor's share of rated power, so the
    // turbine can never promise more than the core can steam. In FIXED
    // mode the caller owns gridLoadMw and physics is on them.
    private boolean gridLoadCoupled = true;
    private double loadShare = 0.5;        // external demand as a fraction of cfg.powerMw
    private double gridLoadMw = 1600.0;    // effective external demand (fixed mode or last coupled value)
    private double gridHz = 50.0;
    private double loopVolumeM3 = 600.0;
    private double pressureMpa = 7.0;
    private boolean loadShedActive = false;

    /** Motor ramp: fraction of full speed change per second. */
    private static final double PUMP_RAMP = 0.1;

    /**
     * Aux-pump motor ramp: fraction of full speed change per second. Same
     * shape as the main pumps; separate constant so a future re-tune of the
     * main pumps does not silently re-shape the aux lamp inertia.
     */
    private static final double AUX_PUMP_RAMP = 0.1;

    /**
     * Island inertia constant: MW of imbalance needed to swing the grid by
     * 1 Hz per second. A 3.2 GW unit on a small island grid is a big share
     * of the rotating mass, so use a small number - this is what makes the
     * loop respond in seconds instead of drifting for minutes.
     */
    private static final double GRID_INERTIA_MW_HZ = 800.0;

    /**
     * Grid damping, MW per Hz: how much load/generation falls off with
     * frequency error (governor droop plus frequency-sensitive load).
     * This is what turns the bare swing integrator into something that
     * settles instead of ringing forever.
     */
    private static final double DROOP_MW_HZ = 300.0;

    /**
     * Governor integral gain: Hz error -> admission fraction per second.
     * Sized so the island settles from a 2 Hz upset in roughly 20-30 s.
     * Keep it below the stability bound of the swing loop (K
     * * GOV_GAIN * turbineMW / inertia < ~0.15 for a clean 30 s settle);
     * at 3200 MW turbine and 800 inertia that bounds gain near 0.05.
     */
    private static final double GOV_GAIN = 0.03;

    /** Valve servo rate limit: admission fraction per second. */
    private static final double SERVO_RATE = 0.5;

    /** Under/over frequency protection thresholds. */
    private static final double UV_HZ = 47.5;
    private static final double OV_HZ = 52.5;

    public void setPumpDemand(double v) { pumpSpeed = clamp(v, 0.0, 1.0); }

    /**
     * Aux-pump speed demand, 0..1 (start/stop = 0/1, or any intermediate
     * speed). MINIMAL INTERFACE (zz-core v1, decided 2026-12-23): command
     * + inertia feedback only. The resulting speed feeds NO physics -
     * steam, loop volume and pressure ignore it; feedwater/level stays the
     * CVS placeholder. Control-room lamps and start/stop only.
     */
    public void setAuxPumpDemand(double v) { auxPumpSpeed = clamp(v, 0.0, 1.0); }

    /** External demand as a fraction of actual reactor power (coupled mode). */
    public void setLoadShare(double f) { loadShare = clamp(f, 0.0, 1.0); }

    /**
     * Switch the island load convention. coupled=true: demand = loadShare *
     * actual reactor MW, physics owns the balance. coupled=false: caller's
     * fixed gridLoadMw stands and a core/steam shortfall will drop frequency
     * into protection - that is physically honest, not a bug.
     */
    public void setGridLoadCoupled(boolean coupled) { gridLoadCoupled = coupled; }
    public boolean gridLoadCoupled() { return gridLoadCoupled; }

    /** Fixed-mode only: absolute external demand in MW. */
    public void setGridLoadMw(double mw) { gridLoadMw = Math.max(0.0, mw); }

    /**
     * Operator action: restore demand after a latched UFLS shed. Clears the
     * latch and sets the new demand level. Real UFLS never auto-releases;
     * restoration is always manual, so this exists for the operator path.
     */
    public void restoreGridLoad(double mw) {
        gridLoadMw = Math.max(0.0, mw);
        shedLatched = false;
        loadShedActive = false;
    }

    /**
     * Base admission valve, 0..1. The governor adds a rate-limited integral
     * trim on top of this to chase 50 Hz; the result is clamped to 0..1.
     * Operators set the base; the trim keeps the island alive.
     */
    public void setTurbineAdmission(double v) {
        baseAdmission = clamp(v, 0.0, 1.0);
    }

    private double baseAdmission = 0.5;

    public void step(SimConfig cfg, double reactorMw, double dt) {
        // Island load convention. Coupled (default): external demand tracks
        // the reactor's ACTUAL power times the share, gridLoad ~ P*share.
        // The turbine can then only take what the core can steam - no
        // phantom "the grid always has work" assumption, and post-scram the
        // load decays with the core instead of stranding the island.
        // Frequency transients still exist from load-share changes and pump
        // trips; only the structural imbalance is gone.
        double effectiveLoadMw = gridLoadMw;
        if (gridLoadCoupled) {
            // Keep following the share even after a shed latch: the latch
            // freezes the shed action, not the coupling. Otherwise the load
            // freezes at the shed value and frequency strands low after a
            // trip even though both sides are decaying together.
            gridLoadMw = loadShare * reactorMw;
            effectiveLoadMw = gridLoadMw;
        }

        // pumps: inertia
        pumpSpeedActual += clamp(pumpSpeed - pumpSpeedActual, -PUMP_RAMP * dt, PUMP_RAMP * dt);
        // aux pumps: inertia only. Feedback for lamps; feeds no physics.
        auxPumpSpeedActual += clamp(auxPumpSpeed - auxPumpSpeedActual,
                -AUX_PUMP_RAMP * dt, AUX_PUMP_RAMP * dt);

        // steam produced tracks reactor power once pumps move it
        double steamMw = reactorMw * clamp(pumpSpeedActual, 0.0, 1.0);

        // Governor: trim on frequency error, rate-limited.
        // Without this the fixed admission could never match an island load
        // and frequency pinned to protection and stayed there.
        // Gain must stay below the stability bound set by the grid swing
        // dynamics (K < 2*inertia/(steamMW*tau_grid) with tau_grid~30 s);
        // 0.02 is well inside it, so no limit cycle.
        double hzError = islandFreqHz - 50.0;
        double trimCmd = -hzError * GOV_GAIN; // low Hz -> open more
        double maxTrimStep = 0.01 * dt; // admission trim rate limit, fraction/s
        admissionTrim += clamp(trimCmd * dt, -maxTrimStep, maxTrimStep);
        admissionTrim = clamp(admissionTrim, -baseAdmission, 1.0 - baseAdmission);

        double turbineAdmission = clamp(baseAdmission + admissionTrim, 0.0, 1.0);
        // Ramp the actual valve toward the command with the servo time
        // constant (a few seconds); a step-admission would kick the island.
        admissionActual += clamp(turbineAdmission - admissionActual,
                -SERVO_RATE * dt, SERVO_RATE * dt);
        double turbineMw = steamMw * admissionActual;

        // Island grid: imbalance moves frequency (swing equation, crude but
        // monotone). Keep the true frequency in islandFreqHz and only expose
        // a clamped copy - clamping the integrator state made the governor
        // blind and the loop limit-cycle.
        //
        // Damping: a bare integrator on imbalance never settles - it rings
        // around the load target forever. Real grids have governor/AGC
        // damping and load that falls with frequency, so add a proportional
        // droop term proportional to the frequency error. This is the part
        // that actually makes the island settle instead of hunting.
        double imbalanceMw = turbineMw - effectiveLoadMw
                - DROOP_MW_HZ * (islandFreqHz - 50.0);
        islandFreqHz += imbalanceMw / GRID_INERTIA_MW_HZ * dt;
        islandFreqHz = clamp(islandFreqHz, 40.0, 60.0);
        gridHz = clamp(islandFreqHz, 45.0, 55.0);

        // Under/over frequency protection. Real UFLS latches: once it has
        // shed load to the surviving generation, the island runs the shed
        // schedule until an operator restores demand. Auto-release with a
        // deadband let the governor chase a moving load target and the
        // island hunt forever.
        if (!shedLatched && (islandFreqHz <= UV_HZ || islandFreqHz >= OV_HZ)) {
            gridLoadMw = turbineMw; // shed to surviving generation; latched
            loadShedActive = true;
            shedLatched = true;
        }
        // Once latched, the effective demand stays pinned to what the
        // turbine can actually deliver, even if coupling would re-raise it.
        // Operator restore (restoreGridLoad) clears the latch.
        if (shedLatched && gridLoadCoupled) {
            gridLoadMw = Math.min(gridLoadMw, turbineMw);
        }

        // ---- PLACEHOLDER: chemical volume / feedwater (化容) ----
        // Fixed leak drains loop volume into pressure. No make-up flow, no
        // letdown, no volume-control tank, no boration. Pressure is open-loop
        // and only drifts down. The aux pump speed does NOT enter this block
        // (zz-core v1 keeps feedwater a lamp); replace this block for real
        // primary-circuit volume control.
        double leak = 0.02; // %/min-ish
        loopVolumeM3 -= leak * dt * 0.1;
        pressureMpa = 7.0 * (loopVolumeM3 / 600.0);
        pressureMpa = clamp(pressureMpa, 0.0, 12.0);

        this.lastTurbineMw = turbineMw;
        this.lastSteamMw = steamMw;
        this.lastAdmission = turbineAdmission;
    }

    private double lastTurbineMw;
    private double lastSteamMw;
    private double lastAdmission;

    public double pumpSpeedActual() { return pumpSpeedActual; }
    /** Aux-pump actual speed (motor inertia applied); display/lamps only. */
    public double auxPumpSpeedActual() { return auxPumpSpeedActual; }
    public double turbineMw() { return lastTurbineMw; }
    public double steamMw() { return lastSteamMw; }
    public double turbineAdmission() { return lastAdmission; }
    public double gridHz() { return gridHz; }
    public double gridLoadMw() { return gridLoadMw; }
    public double pressureMpa() { return pressureMpa; }
    public boolean loadShedActive() { return loadShedActive; }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}