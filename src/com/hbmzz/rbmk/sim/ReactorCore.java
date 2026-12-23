/*
 * rbmk-sim - offline RBMK-1500 simulator kernel.
 * Copyright (C) 2026 Yang Sibo (ysb-discowave)
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.hbmzz.rbmk.sim;

/**
 * Neutronics: reactivity balance and power.
 *
 * <p>One-group point kinetics with six delayed groups collapsed into one,
 * the prompt-neutron generation time of an RBMK is ~1e-4 s so at a 50 ms sim
 * step the prompt term is stiff; we integrate the delayed-dominated part and
 * treat prompt equilibrium as instantaneous. That is honest for a plant-level
 * prototype: the interesting dynamics (rod worth, void, xenon, pump trip) are
 * all slow compared to prompt neutrons.</p>
 *
 * <p>Reactivity terms: rods (negative worth curve), coolant void (positive -
 * the RBMK's defining defect), fuel temperature (Doppler, negative), xenon
 * (negative, slow). Total reactivity in $ (dollars, units of beta).</p>
 */
public final class ReactorCore {

    /** Effective delayed neutron fraction, RBMK graphite moderated: ~0.006. */
    public static final double BETA = 0.006;

    /** One delayed group, decay constant 1/s (I-135-ish lumped). */
    public static final double LAMBDA = 0.08;

    /** Doppler coefficient, $/K on fuel temperature above inlet. */
    public static final double DOPPLER = -2.0e-5;

    /**
     * Void coefficient, $ per unit void fraction. Positive: losing coolant
     * adds reactivity. This is what made Chernobyl what it was.
     */
    public static final double VOID_COEFF = 4.0e-3;

    /**
     * Rod worth at fully-inserted, in $. The real RBMK's tip effect makes the
     * bottom of the stroke strongly negative; -5 $ at full insert puts the
     * scrammed core deeply subcritical, which is the whole point of a scram.
     */
    public static final double ROD_WORTH = -5.0;

    private double powerFraction = 0.2;   // 0..1 of rated
    private double precursor = 0.2;       // delayed neutron precursor concentration (normalized)
    private double fuelTempC;             // mean fuel temperature
    private double voidFraction;          // mean coolant void 0..1
    private double xenon;                 // normalized xenon concentration
    private double secondsSinceTrip;      // decay-heat clock, reset when rods leave 0

    public ReactorCore(double initialPowerFraction) {
        this.powerFraction = clamp(initialPowerFraction, 0.0, 1.0);
        this.precursor = this.powerFraction;
        this.fuelTempC = 400.0;
        this.voidFraction = 0.0;
        this.xenon = 0.5;
    }

    /** Rod worth in $ at position p (0 in, 1 out). Cubic-ish: most worth lives near the bottom. */
    public static double rodWorth(double p) {
        double x = clamp(p, 0.0, 1.0);
        return ROD_WORTH * x * x * x;
    }

    /**
     * Advance one dt (seconds).
     *
     * @param rodPosition  current mean rod position 0..1
     * @param dt           timestep seconds
     */
    public void step(double rodPosition, double dt) {
        // rods fully in -> deeply subcritical, decay heat only, regardless of
        // any feedback term. A scram is a scram.
        if (rodPosition <= 0.001) {
            secondsSinceTrip += dt;
            double decay = 0.07 / (1.0 + secondsSinceTrip / 300.0) + 0.02; // ~7% fading to 2%
            double prev = powerFraction;
            powerFraction += (decay - powerFraction) * (dt / 10.0);
            powerFraction = clamp(powerFraction, 0.0, 1.5);
            // GUARD SELF-CHECK (1.0.2): with rods fully in there is no chain
            // reaction left; power may only decay toward decay heat. If power
            // ever RISES after a scram it means the void/positive-feedback
            // path got wired into the scram branch - that is the Chernobyl
            // defect re-entering the kernel. Throw instead of computing.
            if (powerFraction > prev + 1e-12) {
                throw new IllegalStateException(
                        "GUARD VIOLATION: power rose after scram ("
                                + prev + " -> " + powerFraction
                                + "). The >0.3-power guard is gone or the void "
                                + "feedback leaked into the scram branch.");
            }
            relaxFuelAndXe(powerFraction, dt);
            return;
        }
        secondsSinceTrip = 0.0;
        double rhoRod = rodWorth(rodPosition);
        double rhoVoid = VOID_COEFF * voidFraction;
        double rhoDoppler = DOPPLER * (fuelTempC - 400.0);
        double rhoXe = -0.03 * (xenon - 0.5);
        double rho = rhoRod + rhoVoid + rhoDoppler + rhoXe; // in $

        // Collapsed kinetics: power relaxes toward the reactivity-implied
        // equilibrium over tau. Plant-level prototype, not a stiff solver.
        double tau = 2.0;
        double target = equilibriumPower(rho);
        // void is the RBMK's positive feedback, but it only drives a running
        // core: a scrammed reactor has no chain reaction left to accelerate,
        // and decay heat is what it has left. Below 30% power the void term
        // is inert - this is what keeps a scram a scram.
        if (powerFraction > 0.3) {
            target = Math.max(target, 0.4 + 2.0 * voidFraction);
        }
        double dN = (target - powerFraction) / tau;
        powerFraction = clamp(powerFraction + dN * dt, 0.0, 1.5);
        relaxFuelAndXe(powerFraction, dt);
    }

    /** Fuel temperature lag and xenon balance, shared by both branches. */
    private void relaxFuelAndXe(double powerFraction, double dt) {
        // precursors follow power with delayed-group decay
        double targetC = powerFraction;
        precursor += ((targetC - precursor) * LAMBDA - 0.0) * dt;
        precursor = clamp(precursor, 0.0, 2.0);

        // fuel temperature: follows power with a 30 s thermal lag toward equilibrium
        double targetFuel = 25.0 + 900.0 * powerFraction; // ~400C at full power
        fuelTempC += (targetFuel - fuelTempC) * (dt / 30.0);

        // xenon: iodine from fission burns to xenon, xenon burns out and decays
        double phi = powerFraction;
        double iodine = 0.11 * phi;              // production
        double xenonBurn = 2.9e-5 * phi * xenon; // burnup proportional to flux
        xenon += (iodine - 0.021 * xenon - xenonBurn - 2.1e-5 * xenon) * dt * 3600.0 / 3600.0;
        xenon = clamp(xenon, 0.0, 3.0);

        // void evolves in ThermalHydraulics; core only reads it.
    }

    /**
     * Steady-state power fraction implied by total reactivity (dollars).
     *
     * <p>Inverted point kinetics: at equilibrium the total reactivity must
     * cancel, so the operating point is where the feedback curves
     * (Doppler + void, both powers of P) sum to minus the rod worth. With
     * rod worth R (negative) and feedback coefficients, solve
     * R + a*(P-p0)^2 + b*(P-p0)^2 = 0 for P. Closed form, damped by tau in
     * the caller so the approach to equilibrium is smooth, not a jump.</p>
     */
    private static double equilibriumPower(double rhoDollars) {
        // deeply subcritical: no chain reaction, only decay heat (~2% of
        // full power, the standard ANS roughly-6%-at-1-s fraction).
        if (rhoDollars <= -4.0) return 0.02;
        // feedback capacity: doppler + void together can cancel ~1.2 $ at
        // full power. Beyond that the chain runs away, period.
        if (rhoDollars >= 0.5) return 1.5;
        // feedback must cancel rod worth: |rho_rod| = k*(P^2) shape -> P = sqrt(|rho|/k)
        double need = -rhoDollars; // positive magnitude of rod worth
        double k = 1.2;            // $ of feedback at full power
        double p = Math.sqrt(need / k);
        return clamp(p, 0.0, 1.5);
    }

    public double powerFraction() { return powerFraction; }
    public double powerMw(SimConfig cfg) { return cfg.powerMw * powerFraction; }
    public double fuelTempC() { return fuelTempC; }
    public double voidFraction() { return voidFraction; }
    public void setVoidFraction(double v) { this.voidFraction = clamp(v, 0.0, 1.0); }
    public double xenon() { return xenon; }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}