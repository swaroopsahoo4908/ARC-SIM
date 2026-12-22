package com.arc.sim;

import info.openrocket.core.rocketcomponent.TrapezoidFinSet;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Flies Weather-Driven Design's design points (ballast, fin height, parachute hole) for the solver, several at once when the CPU
 * allows. The solver's searches are sequential (each step depends on the last), so it asks ahead: the points a step
 * might need next (the Newton probes, the next Levenberg-Marquardt trials, the next levels of a bisection, both
 * sides of a pattern-search move) go out together, and the solver then walks them in its usual order, ignoring the
 * ones its path didn't take. Every point is flown exactly as the one-thread solver would fly it, so the design it
 * converges to, and every number it prints, is the same; it just gets there in fewer rounds.
 *
 * <p>With one thread a batch is lazy: a point flies on the solver's own runner only when it's read, in the order
 * it's read, which is exactly the original one-at-a-time behaviour.
 */
final class DesignFlights implements AutoCloseable {

    /** One point: ballast total (kg), fin height (m), parachute hole radius (m). */
    record Point(double ballastKg, double finHeightM, double holeRadiusM) {
    }

    private record Worker(SimRunner runner, RocketComponents.BallastControl ballast, TrapezoidFinSet fin,
                          RocketComponents.ParachuteHoleControl hole) {
    }

    private final SimRunner runner;
    private final RocketComponents.BallastControl ballast;
    private final TrapezoidFinSet fin;
    private final RocketComponents.ParachuteHoleControl hole;
    private final double sweepM;
    private final EnvironmentPoint env;
    private final BlockingQueue<Worker> workers;
    private final ExecutorService pool;
    final int threads;

    DesignFlights(SimRunner runner, RocketComponents.BallastControl ballast, TrapezoidFinSet fin,
                  RocketComponents.ParachuteHoleControl hole, double sweepM, EnvironmentPoint env) {
        this.runner = runner;
        this.ballast = ballast;
        this.fin = fin;
        this.hole = hole;
        this.sweepM = sweepM;
        this.env = env;
        this.threads = ParallelRuns.threadsFor(8);
        if (threads > 1) {
            workers = new ArrayBlockingQueue<>(threads);
            for (int i = 0; i < threads; i++) {
                SimRunner c = runner.copy();
                var rocket = c.getDocument().getRocket();
                workers.add(new Worker(c, ballast.on(rocket), RocketComponents.byId(rocket, fin), hole.on(rocket)));
            }
            pool = ParallelRuns.pool(threads);
        } else {
            workers = null;
            pool = null;
        }
    }

    boolean parallel() {
        return pool != null;
    }

    /** Bisection levels worth flying ahead in one round: a tree of 2^d - 1 points fits in the threads. */
    int lookaheadLevels() {
        int d = 1;
        while ((1 << (d + 1)) - 1 <= threads) d++;
        return d;
    }

    /** Points to fly; read them with {@link Batch#get} in the order the search needs them. */
    Batch fly(List<Point> points) {
        return new Batch(points);
    }

    Batch fly(Point... points) {
        return new Batch(List.of(points));
    }

    final class Batch {
        private final List<Point> points;
        private final SimRunner.FlightResult[] done;
        private final List<Future<SimRunner.FlightResult>> futures;

        private Batch(List<Point> points) {
            this.points = points;
            this.done = new SimRunner.FlightResult[points.size()];
            if (pool == null) {
                futures = null;
                return;
            }
            Long seed = runner.seed();
            futures = new ArrayList<>(points.size());
            for (Point p : points) {
                futures.add(pool.submit(() -> {
                    Worker w = workers.take();
                    try {
                        if (seed == null) w.runner.clearSeed();
                        else w.runner.setSeed(seed);
                        return flyOn(w.runner, w.ballast, w.fin, w.hole, p);
                    } finally {
                        workers.add(w);
                    }
                }));
            }
        }

        SimRunner.FlightResult get(int i) {
            if (done[i] != null) return done[i];
            if (futures == null) {
                done[i] = flyOn(runner, ballast, fin, hole, points.get(i));
                return done[i];
            }
            try {
                done[i] = futures.get(i).get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                cancel();
                done[i] = SimRunner.FlightResult.failure("cancelled");
            } catch (ExecutionException e) {
                done[i] = SimRunner.FlightResult.failure(String.valueOf(e.getCause()));
            }
            return done[i];
        }

        Point point(int i) {
            return points.get(i);
        }

        int size() {
            return points.size();
        }

        /** Drops the points the search didn't need. */
        void cancel() {
            if (futures != null) for (Future<?> f : futures) f.cancel(false);
        }
    }

    private SimRunner.FlightResult flyOn(SimRunner r, RocketComponents.BallastControl b, TrapezoidFinSet f,
                                         RocketComponents.ParachuteHoleControl h, Point p) {
        b.setTotalKg(p.ballastKg);
        f.setHeight(p.finHeightM);
        f.setSweep(sweepM);
        h.setHoleRadiusM(p.holeRadiusM);
        return r.run(env);
    }

    @Override
    public void close() {
        if (pool != null) pool.shutdownNow();
    }
}
