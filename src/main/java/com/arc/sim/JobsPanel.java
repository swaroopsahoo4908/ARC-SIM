package com.arc.sim;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The job list along the bottom of the window. Every job gets its own row: status, name, progress bar with the
 * processed/total count, elapsed time, ETA and a Cancel button. Jobs run side by side on a pool; "Run at once" sets
 * how many, and the rest wait in the queue with a Queued row. Finished rows clear themselves after a few seconds;
 * failed ones stay until dismissed.
 */
public final class JobsPanel extends JPanel {

    public interface Job {
        void run(ProgressListener listener) throws Exception;
    }

    /** Name of the job the current thread works for (inherited by threads a job starts), for log prefixes. */
    public static final InheritableThreadLocal<String> JOB_TAG = new InheritableThreadLocal<>();

    private static final int ROW_HEIGHT = 30, VISIBLE_ROWS = 4, KEEP_FINISHED_MS = 8000;

    private enum State { QUEUED, RUNNING, DONE, STOPPED, FAILED }

    private final ThreadPoolExecutor pool;
    private final JPanel rowsPanel = new JPanel();
    private final JScrollPane scroll;
    private final List<Row> rows = new ArrayList<>();       // EDT only
    private final JLabel summary = new JLabel("Idle");
    private final JSpinner atOnce;
    private final JButton cancelAll = new JButton("Cancel All");
    private final Consumer<String> log;
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger counter = new AtomicInteger();
    private java.util.function.IntConsumer heightListener = d -> { };
    private int shownHeight;

    public JobsPanel(Consumer<String> log) {
        super(new BorderLayout());
        this.log = log;
        int cores = Runtime.getRuntime().availableProcessors();
        int initial;
        try {
            initial = Integer.parseInt(AppConfig.get().getField("jobs.atOnce", String.valueOf(Math.min(4, Math.max(2, cores / 2)))));
        } catch (NumberFormatException e) {
            initial = 2;
        }
        initial = Math.max(1, Math.min(Math.max(8, cores), initial));
        AtomicInteger threadNo = new AtomicInteger();
        pool = new ThreadPoolExecutor(initial, initial, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "arc-sim-job-" + threadNo.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        atOnce = new JSpinner(new SpinnerNumberModel(initial, 1, Math.max(8, cores), 1));
        atOnce.setToolTipText("How many jobs run at the same time. Each heavy job (a sweep, a 3D CFD run) already "
                + "uses several cores, so running many at once mostly shares the CPU between them.");
        atOnce.addChangeListener(e -> {
            int n = ((Number) atOnce.getValue()).intValue();
            if (n >= pool.getCorePoolSize()) {
                pool.setMaximumPoolSize(n);
                pool.setCorePoolSize(n);
            } else {
                pool.setCorePoolSize(n);
                pool.setMaximumPoolSize(n);
            }
            AppConfig.get().setField("jobs.atOnce", String.valueOf(n));
            refreshSummary();
        });
        summary.setFont(summary.getFont().deriveFont(Font.BOLD));
        cancelAll.setEnabled(false);
        cancelAll.setFont(cancelAll.getFont().deriveFont(Font.BOLD));
        cancelAll.setForeground(Theme.DANGER);
        cancelAll.setToolTipText("Stops every running and queued job. Running jobs stop at their next safe checkpoint "
                + "and keep whatever partial result they had.");
        cancelAll.addActionListener(e -> {
            for (Row r : new ArrayList<>(rows)) r.cancel();
        });

        rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));
        scroll = new JScrollPane(rowsPanel);
        scroll.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.SEPARATOR), new EmptyBorder(2, 4, 2, 4)));
        scroll.getVerticalScrollBar().setUnitIncrement(ROW_HEIGHT);
        add(scroll, BorderLayout.CENTER);
        setVisible(false);

        Timer ticker = new Timer(1000, e -> {
            long now = System.currentTimeMillis();
            for (Row r : new ArrayList<>(rows)) {
                r.tick(now);
                if ((r.state == State.DONE || r.state == State.STOPPED) && now - r.endedAt > KEEP_FINISHED_MS) remove(r);
            }
        });
        ticker.start();
    }

    /** The "Idle / 2 running, 1 queued" label for the status bar. */
    public JLabel summaryLabel() {
        return summary;
    }

    /** "Run at once" label and spinner for the status bar. */
    public JPanel concurrencyControl() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        p.add(new JLabel("Run at once"));
        p.add(atOnce);
        return p;
    }

    public JButton cancelAllButton() {
        return cancelAll;
    }

    /** Called with the change in this panel's height whenever rows come or go, so the window can make room. */
    public void onHeightChange(java.util.function.IntConsumer listener) {
        heightListener = listener;
    }

    public int runningCount() {
        return running.get();
    }

    /** Queues a job; it starts as soon as a slot is free. Safe to call from any thread. */
    public void submit(String name, Job job) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> submit(name, job));
            return;
        }
        Row row = new Row(name, counter.incrementAndGet());
        rows.add(row);
        rowsPanel.add(row.panel);
        relayout();
        log.accept(">>> Queued: " + name + (running.get() >= pool.getCorePoolSize() ? " (waiting for a free slot)" : "") + "\n");
        row.future = pool.submit(() -> runRow(row, job));
        refreshSummary();
    }

    private void runRow(Row row, Job job) {
        if (row.cancelRequested) return;
        running.incrementAndGet();
        JOB_TAG.set(row.tag);
        long start = System.currentTimeMillis();
        SwingUtilities.invokeLater(() -> row.start(start));
        log.accept(">>> Starting: " + row.name + "\n");
        State end;
        String detail;
        try {
            job.run((processed, total, eta) -> SwingUtilities.invokeLater(() -> row.progress(processed, total, eta)));
            boolean stopped = row.cancelRequested || Thread.currentThread().isInterrupted();
            end = stopped ? State.STOPPED : State.DONE;
            detail = stopped ? "stopped" : "done";
            log.accept(String.format(Locale.ROOT, ">>> %s: %s (%.1fs)%n", stopped ? "Stopped" : "Finished", row.name,
                    (System.currentTimeMillis() - start) / 1000.0));
        } catch (InterruptedException | CancellationException ex) {
            end = State.STOPPED;
            detail = "stopped";
            log.accept(">>> Stopped: " + row.name + "\n");
        } catch (Exception ex) {
            boolean stopped = row.cancelRequested && (ex.getCause() instanceof InterruptedException
                    || String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT).contains("cancel"));
            end = stopped ? State.STOPPED : State.FAILED;
            detail = stopped ? "stopped" : String.valueOf(ex.getMessage());
            if (stopped) {
                log.accept(">>> Stopped: " + row.name + "\n");
            } else {
                log.accept(">>> FAILED: " + row.name + " -- " + ex + "\n");
                for (StackTraceElement el : ex.getStackTrace()) log.accept("    at " + el + "\n");
            }
        } finally {
            JOB_TAG.remove();
            running.decrementAndGet();
            Thread.interrupted();   // clear a cancel interrupt before the pool reuses this thread
        }
        State fe = end;
        String fd = detail;
        SwingUtilities.invokeLater(() -> {
            row.finish(fe, fd);
            refreshSummary();
        });
    }

    private void remove(Row r) {
        rows.remove(r);
        rowsPanel.remove(r.panel);
        relayout();
        refreshSummary();
    }

    private void relayout() {
        int n = rows.size();
        setVisible(n > 0);
        int h = Math.min(n, VISIBLE_ROWS) * ROW_HEIGHT + 8;
        scroll.setPreferredSize(new Dimension(10, h));
        rowsPanel.revalidate();
        rowsPanel.repaint();
        revalidate();
        if (getParent() != null) getParent().revalidate();
        int now = n > 0 ? h : 0;
        if (now != shownHeight) {
            int delta = now - shownHeight;
            shownHeight = now;
            heightListener.accept(delta);
        }
    }

    private void refreshSummary() {
        int run = 0, queued = 0;
        for (Row r : rows) {
            if (r.state == State.RUNNING) run++;
            else if (r.state == State.QUEUED) queued++;
        }
        summary.setText(run == 0 && queued == 0 ? "Idle"
                : run + " running" + (queued > 0 ? ", " + queued + " queued" : ""));
        cancelAll.setEnabled(run + queued > 0);
    }

    // ------------------------------------------------------------------------------------------------- one row

    private final class Row {
        final String name, tag;
        final JPanel panel = new JPanel(new BorderLayout(8, 0));
        final JLabel stateLabel = new JLabel();
        final JLabel nameLabel;
        final JProgressBar bar = new JProgressBar(0, 1000);
        final JLabel timeLabel = new JLabel(" ");
        final JButton button = new JButton("Cancel");
        volatile boolean cancelRequested;
        volatile Future<?> future;
        State state = State.QUEUED;
        long startedAt, endedAt;
        double eta = Double.NaN;

        Row(String name, int number) {
            this.name = name;
            this.tag = "#" + number;
            nameLabel = new JLabel(tag + "  " + name);
            nameLabel.setToolTipText(name);
            Dimension nd = new Dimension(300, 20);
            nameLabel.setPreferredSize(nd);
            nameLabel.setMinimumSize(nd);
            stateLabel.setPreferredSize(new Dimension(72, 20));
            stateLabel.setFont(stateLabel.getFont().deriveFont(Font.BOLD, 11f));
            bar.setStringPainted(true);
            bar.setPreferredSize(new Dimension(260, 18));
            timeLabel.setPreferredSize(new Dimension(230, 20));
            timeLabel.setFont(timeLabel.getFont().deriveFont(11f));
            button.setMargin(new Insets(1, 8, 1, 8));
            button.setFont(button.getFont().deriveFont(11f));
            button.addActionListener(e -> {
                if (state == State.QUEUED || state == State.RUNNING) cancel();
                else remove(this);
            });
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
            left.add(stateLabel);
            left.add(nameLabel);
            left.add(bar);
            left.add(timeLabel);
            panel.add(left, BorderLayout.CENTER);
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
            right.add(button);
            panel.add(right, BorderLayout.EAST);
            panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW_HEIGHT));
            panel.setPreferredSize(new Dimension(900, ROW_HEIGHT));
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);
            show(State.QUEUED);
            bar.setString("waiting for a free slot");
        }

        void show(State s) {
            state = s;
            switch (s) {
                case QUEUED: stateLabel.setText("Queued"); stateLabel.setForeground(Color.GRAY); break;
                case RUNNING: stateLabel.setText("Running"); stateLabel.setForeground(new Color(0x1f5fa8)); break;
                case DONE: stateLabel.setText("Done"); stateLabel.setForeground(new Color(0x2e7d32)); break;
                case STOPPED: stateLabel.setText("Stopped"); stateLabel.setForeground(new Color(0x9a6a00)); break;
                default: stateLabel.setText("Failed"); stateLabel.setForeground(Theme.DANGER); break;
            }
        }

        void start(long t) {
            if (state != State.QUEUED) return;
            startedAt = t;
            show(State.RUNNING);
            bar.setIndeterminate(true);
            bar.setString("starting");
            refreshSummary();
        }

        void progress(long processed, long total, double etaSeconds) {
            if (state != State.RUNNING) return;
            if (total > 0) {
                bar.setIndeterminate(false);
                bar.setValue((int) Math.max(0, Math.min(1000, Math.round(1000.0 * processed / total))));
                bar.setString(String.format(Locale.ROOT, "%,d / %,d  (%.0f%%)", processed, total, 100.0 * processed / total));
            }
            eta = etaSeconds;
            tick(System.currentTimeMillis());
        }

        void tick(long now) {
            if (state == State.RUNNING) {
                String el = EtaTracker.formatDuration((now - startedAt) / 1000.0);
                timeLabel.setText("elapsed " + el + (Double.isNaN(eta) ? "" : "   ETA " + EtaTracker.formatDuration(eta)));
            }
        }

        void cancel() {
            cancelRequested = true;
            if (state == State.QUEUED) {
                if (future != null) future.cancel(false);
                finish(State.STOPPED, "cancelled before it started");
                log.accept(">>> Cancelled before starting: " + name + "\n");
                refreshSummary();
            } else if (state == State.RUNNING && future != null) {
                future.cancel(true);
                bar.setString("stopping at the next safe checkpoint...");
                button.setEnabled(false);
                log.accept("Cancel requested for " + name + " -- stopping at the next safe checkpoint...\n");
            }
        }

        void finish(State s, String detail) {
            if (state == State.DONE || state == State.STOPPED || state == State.FAILED) return;
            endedAt = System.currentTimeMillis();
            show(s);
            bar.setIndeterminate(false);
            if (s == State.DONE) {
                bar.setValue(1000);
                bar.setString("complete");
            } else {
                bar.setString(detail.length() > 60 ? detail.substring(0, 57) + "..." : detail);
            }
            if (startedAt > 0) {
                timeLabel.setText("took " + EtaTracker.formatDuration((endedAt - startedAt) / 1000.0));
            } else {
                timeLabel.setText(" ");
            }
            button.setEnabled(true);
            button.setText("Dismiss");
        }
    }
}
