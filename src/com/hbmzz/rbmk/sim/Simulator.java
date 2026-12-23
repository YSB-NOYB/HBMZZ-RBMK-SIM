/*
 * rbmk-sim - offline RBMK-1500 simulator kernel.
 * Copyright (C) 2026 Yang Sibo (ysb-discowave)
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.hbmzz.rbmk.sim;

/**
 * The coupled plant: core -> hydraulics -> plant -> grid, one tick at a time.
 *
 * <p>Subsystems only talk through this class. Rod position is the single
 * manipulated variable in manual mode; in automatic mode a plain PI-ish
 * controller chases a power setpoint. Reuse the staged-blowup decision layer
 * from the mod by calling into {@code com.hbmzz.rbmk.RbmkTiming} when you
 * want the meltdown sequence; this kernel stops at "reactor is dying" and
 * lets the timing classes decide the fireworks.</p>
 */
public final class Simulator {

    public enum Mode { MANUAL, AUTO }

    private final SimConfig cfg;
    private final ReactorCore core;
    private final ThermalHydraulics hyd;
    private final PlantSystems plant;

    private Mode mode = Mode.MANUAL;
    private double rodPosition = 0.5;      // 0 in, 1 out
    private double powerSetpoint = 0.5;    // AUTO mode target fraction
    private long tick;
    private double elapsedSeconds;

    public Simulator(SimConfig cfg) {
        this(cfg, 0.2);
    }

    public Simulator(SimConfig cfg, double initialPower) {
        this.cfg = cfg;
        this.core = new ReactorCore(initialPower);
        this.hyd = new ThermalHydraulics();
        this.plant = new PlantSystems();
        // start hot-standby-ish: rods mostly out, low power
        this.rodPosition = 0.6;
    }

    /** Advance one tick. dt is fixed (50 ms) to keep the physics deterministic. */
    public void step() {
        double dt = 0.05;

        if (mode == Mode.AUTO) {
            // integral-only controller on power error; rod motion is already
            // rate-limited by the plant, gain is per second.
            double err = powerSetpoint - core.powerFraction();
            rodPosition += err * cfg.autoGain * dt;
            rodPosition = clamp(rodPosition, 0.0, 1.0);
        }

        // order matters: rods move, core responds, hydraulics sees power,
        // plant sees steam, void flows back into the core next tick.
        core.step(rodPosition, dt);
        hyd.step(cfg, core.powerFraction(), plant.pumpSpeedActual(), dt);
        core.setVoidFraction(hyd.voidFraction());
        plant.step(cfg, core.powerMw(cfg), dt);

        tick++;
        elapsedSeconds += dt;
    }

    // ---- operators ------------------------------------------------------

    public void setMode(Mode m) { mode = m; }
    public Mode mode() { return mode; }

    /** MANUAL: set rod position directly. AUTO: ignored. */
    public void setRodPosition(double p) { rodPosition = clamp(p, 0.0, 1.0); }
    public double rodPosition() { return rodPosition; }

    /** AUTO: power setpoint 0..1. */
    public void setPowerSetpoint(double p) { powerSetpoint = clamp(p, 0.0, 1.0); }

    public void setPumpDemand(double v) { plant.setPumpDemand(v); }
    /** Aux pumps (zz-core v1): minimal command interface, lamps only. */
    public void setAuxPumpDemand(double v) { plant.setAuxPumpDemand(v); }
    public void setTurbineAdmission(double v) { plant.setTurbineAdmission(v); }

    /**
     * Island load convention. Coupled (default) is the physically honest
     * one: external demand = loadShare * actual reactor MW, so the turbine
     * can never take more than the core can steam and load decays with the
     * core after a trip. Fixed mode hands MW demand straight to the grid
     * and structural imbalance is the caller's problem.
     */
    public void setGridLoadCoupled(boolean coupled) { plant.setGridLoadCoupled(coupled); }
    public void setLoadShare(double f) { plant.setLoadShare(f); }
    /** Fixed mode only. */
    public void setGridLoadMw(double mw) { plant.setGridLoadMw(mw); }

    /** Operator restore after a latched UFLS shed; clears the latch. */
    public void restoreGridLoad(double mw) { plant.restoreGridLoad(mw); }

    /** Fast-rod-trip style: slam rods in. */
    public void scram() {
        rodPosition = 0.0;
        mode = Mode.MANUAL;
    }

    // ---- readouts -------------------------------------------------------

    public long tickCount() { return tick; }
    public double elapsedSeconds() { return elapsedSeconds; }
    public double powerMw() { return core.powerMw(cfg); }
    public double powerFraction() { return core.powerFraction(); }
    public double fuelTempC() { return core.fuelTempC(); }
    public double voidFraction() { return core.voidFraction(); }
    public double xenon() { return core.xenon(); }
    public double outletTempC() { return hyd.outletTempC(); }
    public double boilingMargin() { return hyd.boilingMargin(); }
    public double minFlowFraction() { return hyd.minFlowFraction(); }
    public double turbineMw() { return plant.turbineMw(); }
    public double turbineAdmission() { return plant.turbineAdmission(); }
    public boolean loadShedActive() { return plant.loadShedActive(); }
    public double gridHz() { return plant.gridHz(); }
    public double gridLoadMw() { return plant.gridLoadMw(); }
    public double pressureMpa() { return plant.pressureMpa(); }
    /** Aux-pump actual speed; display/lamps only, feeds no physics. */
    public double auxPumpSpeedActual() { return plant.auxPumpSpeedActual(); }

    public SimConfig config() { return cfg; }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}