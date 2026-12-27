package com.sp.launcher;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;

/** Command execution facade over Root (su) or Shizuku (UserService). */
final class RootShell {
    interface Logger {
        void log(String line);
    }

    static final class Result {
        final boolean ok;
        final String out;
        Result(boolean ok, String out) {
            this.ok = ok;
            this.out = out == null ? "" : out.trim();
        }
    }

    interface Runner {
        String name();
        int uid();
        Result exec(String cmd, boolean log, Logger logger);

        default Result copyFile(File local, String remotePath, Logger logger) {
            if (!local.exists()) return new Result(false, "local missing: " + local);
            String parent = remotePath.substring(0, remotePath.lastIndexOf('/'));
            String cmd = "mkdir -p '" + parent + "' && cp '" + local.getAbsolutePath() + "' '"
                    + remotePath + "' && chmod 644 '" + remotePath + "'";
            return exec(cmd, false, logger);
        }
    }

    private static volatile Runner runner;

    private RootShell() {}

    static void setRunner(Runner r) { runner = r; }
    static Runner getRunner() { return runner; }
    static boolean isRoot() { return runner != null && runner.uid() == 0; }
    static boolean available() { return runner != null; }
    static String modeLabel() {
        if (runner == null) return "不可用";
        return runner.name() + " (uid=" + runner.uid() + ")";
    }

    static Result exec(String cmd) {
        return exec(cmd, false, null);
    }

    static Result exec(String cmd, Logger logger) {
        return exec(cmd, true, logger);
    }

    static Result exec(String cmd, boolean log, Logger logger) {
        Runner r = runner;
        if (r == null) return new Result(false, "无可用执行通道（Root 或 Shizuku）");
        return r.exec(cmd, log, logger);
    }

    /** Copy a local file into a privileged path without shell quoting issues. */
    static Result copyToRoot(File local, String remotePath, Logger logger) {
        Runner r = runner;
        if (r == null) return new Result(false, "无可用执行通道（Root 或 Shizuku）");
        return r.copyFile(local, remotePath, logger);
    }

    /** Root backend via su (KernelSU / Magisk). */
    static final class SuRunner implements Runner {
        @Override public String name() { return "Root"; }
        @Override public int uid() { return 0; }

        @Override
        public Result exec(String cmd, boolean log, Logger logger) {
            StringBuilder all = new StringBuilder();
            try {
                Process p = new ProcessBuilder("su", "-c", cmd)
                        .redirectErrorStream(true)
                        .start();
                StreamPump reader = new StreamPump(p.getInputStream(), line -> {
                    all.append(line).append('\n');
                    if (log && logger != null) logger.log(line);
                });
                reader.start();
                int code = p.waitFor();
                reader.join(3000);
                String out = all.toString();
                if (log && logger != null && !out.trim().isEmpty()) {
                    logger.log("  [exit " + code + "]");
                }
                return new Result(code == 0, out);
            } catch (Throwable t) {
                String msg = "exec failed: " + t;
                if (log && logger != null) logger.log(msg);
                return new Result(false, msg);
            }
        }
    }

    static final class StreamPump extends Thread {
        private final InputStream in;
        private final Logger cb;
        StreamPump(InputStream in, Logger cb) {
            this.in = in;
            this.cb = cb;
            setDaemon(true);
        }
        @Override public void run() {
            try {
                InputStreamReader r = new InputStreamReader(in, Charset.forName("UTF-8"));
                char[] buf = new char[2048];
                int n;
                StringBuilder line = new StringBuilder();
                while ((n = r.read(buf)) > 0) {
                    for (int i = 0; i < n; i++) {
                        char c = buf[i];
                        if (c == '\n') {
                            cb.log(line.toString());
                            line.setLength(0);
                        } else if (c != '\r') {
                            line.append(c);
                        }
                    }
                }
                if (line.length() > 0) cb.log(line.toString());
            } catch (IOException ignore) {
            }
        }
    }
}
