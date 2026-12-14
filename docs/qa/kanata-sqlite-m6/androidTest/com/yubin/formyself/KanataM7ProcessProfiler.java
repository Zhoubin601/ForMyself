package com.yubin.formyself;

import android.app.UiAutomation;
import android.os.Debug;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-PID Android OS process, memory (VmHWM/VmRSS), CPU (/proc/<pid>/stat),
 * ART GC, and periodic DB/WAL size profiler for Kanata M7 verification.
 *
 * Strictly enforces per-individual-PID 512 MiB limits without summing distinct
 * renderer PIDs or equating endpoint RSS / JS heap with VmHWM.
 */
final class KanataM7ProcessProfiler implements AutoCloseable {
    static final long LIMIT_512_MIB_KIB = 512L * 1024L;
    private static final long SAMPLE_INTERVAL_MS = 100L;
    private static final double CLK_TCK_HZ = 100.0d;
    private static final String TARGET_PACKAGE = "com.yubin.formyself.m2qa";

    interface SizeTarget {
        long[] sampleDbAndWalBytes() throws IOException;
        String scopeLabel();
    }

    static final class SingleDbTarget implements SizeTarget {
        private final File dbFile;
        private final File walFile;
        private final boolean coldCreate;
        private boolean observedDb;

        SingleDbTarget(File dbFile) {
            this(dbFile, false);
        }

        SingleDbTarget(File dbFile, boolean coldCreate) {
            this.dbFile = dbFile;
            this.walFile = new File(dbFile.getPath() + "-wal");
            this.coldCreate = coldCreate;
        }

        @Override
        public long[] sampleDbAndWalBytes() throws IOException {
            long dbSize;
            try {
                dbSize = regularFileSize(dbFile, false);
            } catch (IOException e) {
                if (!coldCreate || observedDb || !(e.getCause() instanceof ErrnoException)
                        || ((ErrnoException) e.getCause()).errno != OsConstants.ENOENT) throw e;
                // Before a create-mode workload has produced the DB, verify that WAL is also absent.
                try {
                    regularFileSize(walFile, false);
                } catch (IOException walError) {
                    if (walError.getCause() instanceof ErrnoException
                            && ((ErrnoException) walError.getCause()).errno == OsConstants.ENOENT) {
                        return new long[] { 0L, 0L, 0L };
                    }
                    throw walError;
                }
                // DB may have appeared between the two stats; retry rather than counting a false zero.
                dbSize = regularFileSize(dbFile, false);
            }
            observedDb = true;
            return new long[] { dbSize, regularFileSize(walFile, true), 1L };
        }

        @Override
        public String scopeLabel() {
            return "periodic-poll-" + SAMPLE_INTERVAL_MS + "ms-single-db-and-wal";
        }
    }

    static final class ControlRootTarget implements SizeTarget {
        private final File controlRoot;

        ControlRootTarget(File controlRoot) {
            this.controlRoot = controlRoot;
        }

        @Override
        public long[] sampleDbAndWalBytes() throws IOException {
            return KanataM7RotationEvidence.generationSizes(controlRoot);
        }

        @Override
        public String scopeLabel() {
            return "periodic-poll-" + SAMPLE_INTERVAL_MS + "ms-control-root-generations";
        }
    }

    static final class ProcessRecord {
        final String key;
        final int pid;
        final long starttimeTicks;
        final String role;
        String procName;
        String user;
        int ppid;
        String uid;
        int firstSampleIndex;
        int lastSampleIndex;
        long firstSeenElapsedMs;
        long lastSeenElapsedMs;
        boolean seenAtStart;
        boolean seenAtEnd;
        boolean unreadableProc;
        long firstVmRssKiB = -1L;
        long endVmRssKiB = -1L;
        long peakSampledVmRssKiB = -1L;
        long peakVmHwmKiB = -1L;
        long firstCpuTicks = -1L;
        long lastCpuTicks = -1L;

        ProcessRecord(String key, int pid, long starttimeTicks, String role, String procName, String user, int ppid) {
            this.key = key;
            this.pid = pid;
            this.starttimeTicks = starttimeTicks;
            this.role = role;
            this.procName = procName;
            this.user = user;
            this.ppid = ppid;
        }

        long effectivePeakKiB() {
            return Math.max(peakVmHwmKiB, peakSampledVmRssKiB);
        }

        boolean cpuAvailable() {
            return firstCpuTicks >= 0L && lastCpuTicks >= firstCpuTicks;
        }

        double cpuDeltaMs() {
            if (!cpuAvailable()) return -1.0d;
            return ((double) (lastCpuTicks - firstCpuTicks)) * (1000.0d / CLK_TCK_HZ);
        }

        JSONObject toJson(int totalSamples, boolean multipleDistinctRenderers) throws Exception {
            long peakKiB = effectivePeakKiB();
            boolean exited = !seenAtEnd || lastSampleIndex < totalSamples;
            return new JSONObject()
                    .put("pid", pid)
                    .put("starttimeTicks", starttimeTicks)
                    .put("role", role)
                    .put("procName", procName)
                    .put("user", user)
                    .put("uid", uid == null ? JSONObject.NULL : uid)
                    .put("ppid", ppid)
                    .put("firstSeenSample", firstSampleIndex)
                    .put("lastSeenSample", lastSampleIndex)
                    .put("firstSeenElapsedMs", firstSeenElapsedMs)
                    .put("lastSeenElapsedMs", lastSeenElapsedMs)
                    .put("seenAtStart", seenAtStart)
                    .put("seenAtEnd", seenAtEnd)
                    .put("exited", exited)
                    .put("switched", "webview-renderer".equals(role) && multipleDistinctRenderers)
                    .put("unreadableProc", unreadableProc)
                    .put("firstVmRssKiB", firstVmRssKiB >= 0 ? firstVmRssKiB : JSONObject.NULL)
                    .put("endVmRssKiB", endVmRssKiB >= 0 ? endVmRssKiB : JSONObject.NULL)
                    .put("peakSampledVmRssKiB", peakSampledVmRssKiB >= 0 ? peakSampledVmRssKiB : JSONObject.NULL)
                    .put("peakVmHwmKiB", peakVmHwmKiB >= 0 ? peakVmHwmKiB : JSONObject.NULL)
                    .put("effectivePeakKiB", peakKiB >= 0 ? peakKiB : JSONObject.NULL)
                    .put("exceeds512MiB", peakKiB > LIMIT_512_MIB_KIB)
                    .put("cpuAvailable", cpuAvailable())
                    .put("cpuDeltaMs", cpuAvailable() ? cpuDeltaMs() : JSONObject.NULL);
        }
    }

    private final UiAutomation uiAutomation;
    private final SizeTarget sizeTarget;
    private final boolean expectWebViewRenderer;
    private final int myPid;
    private final long startedElapsedMs;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Thread worker;
    private final Map<String, ProcessRecord> records = new LinkedHashMap<>();

    private final Map<String, String> gcBefore = readGcStats();
    private Map<String, String> gcAfter = Collections.emptyMap();
    private long javaHeapPeakBytes = -1L;
    private long nativeHeapPeakBytes = -1L;
    private long dbStartBytes = -1L;
    private long walStartBytes = -1L;
    private long dbEndBytes = -1L;
    private long walEndBytes = -1L;
    private long dbPeakBytes = -1L;
    private long walPeakBytes = -1L;
    private long dbFileCountEnd = -1L;
    private int dbSizeSamples = 0;
    private int dbSizeMissingSamples = 0;
    private String dbSizeMissingReason = null;
    private int sampleCount = 0;
    private int rendererSamples = 0;
    private long concurrentSumRssPeakKiB = -1L;
    private long concurrentSumRssEndKiB = -1L;
    private boolean unreadableRendererObserved = false;

    KanataM7ProcessProfiler(SizeTarget sizeTarget, boolean expectWebViewRenderer) {
        this.uiAutomation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        this.sizeTarget = sizeTarget;
        this.expectWebViewRenderer = expectWebViewRenderer;
        this.myPid = Process.myPid();
        this.startedElapsedMs = SystemClock.elapsedRealtime();
        sampleOnce(true, false);
        this.worker = new Thread(() -> {
            while (running.get()) {
                SystemClock.sleep(SAMPLE_INTERVAL_MS);
                if (running.get()) {
                    sampleOnce(false, false);
                }
            }
        }, "m7-proc-profiler");
        this.worker.start();
    }

    private static long regularFileSize(File f, boolean absentAllowed) throws IOException {
        try {
            android.system.StructStat st = Os.lstat(f.getPath());
            if (!OsConstants.S_ISREG(st.st_mode)) {
                throw new IOException("UNEXPECTED_NON_REGULAR_FILE:" + f.getName());
            }
            return st.st_size;
        } catch (ErrnoException e) {
            if (absentAllowed && e.errno == OsConstants.ENOENT) return 0L;
            throw new IOException("STAT_FAILED:" + f.getName(), e);
        }
    }

    private static Map<String, String> readGcStats() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : new String[] {
                "art.gc.gc-count",
                "art.gc.gc-time",
                "art.gc.blocking-gc-count",
                "art.gc.blocking-gc-time",
                "art.gc.bytes-allocated",
                "art.gc.bytes-freed"
        }) {
            String v = Debug.getRuntimeStat(key);
            if (v != null) out.put(key, v);
        }
        return out;
    }

    private String runShell(String cmd) {
        try {
            ParcelFileDescriptor pfd = uiAutomation.executeShellCommand(cmd);
            if (pfd == null) return "";
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(pfd.getFileDescriptor()), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) != -1) {
                    sb.append(buf, 0, n);
                }
                return sb.toString();
            } finally {
                try { pfd.close(); } catch (IOException ignored) {}
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readLocalFile(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (IOException ignored) {
            return "";
        }
    }

    private static long[] parseProcStat(String statLine) {
        if (statLine == null || statLine.isEmpty()) return null;
        int closeParen = statLine.lastIndexOf(')');
        if (closeParen < 0 || closeParen + 2 >= statLine.length()) return null;
        String[] rest = statLine.substring(closeParen + 2).trim().split("\\s+");
        if (rest.length <= 19) return null;
        try {
            long utime = Long.parseLong(rest[11]);
            long stime = Long.parseLong(rest[12]);
            long starttime = Long.parseLong(rest[19]);
            long ppid = Long.parseLong(rest[1]);
            return new long[] { utime + stime, starttime, ppid };
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static final class StatusParsed {
        long vmRss = -1L;
        long vmHwm = -1L;
        String uid = null;
    }

    private static StatusParsed parseProcStatus(String statusText) {
        StatusParsed p = new StatusParsed();
        if (statusText == null || statusText.isEmpty()) return p;
        for (String line : statusText.split("\n")) {
            if (line.startsWith("VmRSS:")) {
                String d = line.replaceAll("[^0-9]", "");
                if (!d.isEmpty()) p.vmRss = Long.parseLong(d);
            } else if (line.startsWith("VmHWM:")) {
                String d = line.replaceAll("[^0-9]", "");
                if (!d.isEmpty()) p.vmHwm = Long.parseLong(d);
            } else if (line.startsWith("Uid:")) {
                String[] parts = line.substring(4).trim().split("\\s+");
                if (parts.length > 0) p.uid = parts[0];
            }
        }
        return p;
    }

    private void sampleDbAndWal() {
        if (sizeTarget == null) return;
        try {
            long[] sizes = sizeTarget.sampleDbAndWalBytes();
            long db = sizes[0];
            long wal = sizes[1];
            dbFileCountEnd = sizes.length >= 3 ? sizes[2] : 1L;
            if (dbStartBytes < 0L) dbStartBytes = db;
            if (walStartBytes < 0L) walStartBytes = wal;
            dbEndBytes = db;
            walEndBytes = wal;
            dbPeakBytes = Math.max(dbPeakBytes, db);
            walPeakBytes = Math.max(walPeakBytes, wal);
            dbSizeSamples++;
        } catch (IOException | SecurityException e) {
            dbSizeMissingSamples++;
            dbSizeMissingReason = e.getMessage();
        }
    }

    private boolean hasRecordedPid(int pid) {
        for (ProcessRecord rec : records.values()) {
            if (rec.pid == pid) return true;
        }
        return false;
    }

    synchronized void sampleOnce(boolean atStart, boolean atEnd) {
        sampleCount++;
        long elapsedMs = SystemClock.elapsedRealtime() - startedElapsedMs;
        Runtime rt = Runtime.getRuntime();
        javaHeapPeakBytes = Math.max(javaHeapPeakBytes, rt.totalMemory() - rt.freeMemory());
        nativeHeapPeakBytes = Math.max(nativeHeapPeakBytes, Debug.getNativeHeapAllocatedSize());
        sampleDbAndWal();

        int sampleRssSumKiBValidCount = 0;
        long sampleRssSumKiB = 0L;

        // Always sample self main process directly without waiting for shell
        StatusParsed selfStatus = parseProcStatus(readLocalFile("/proc/self/status"));
        long[] selfStat = parseProcStat(readLocalFile("/proc/self/stat"));
        if (selfStat != null && selfStatus.vmRss > 0L) {
            sampleRssSumKiB += selfStatus.vmRss;
            sampleRssSumKiBValidCount++;
            String selfKey = myPid + ":" + selfStat[1];
            ProcessRecord selfRec = records.get(selfKey);
            if (selfRec == null) {
                selfRec = new ProcessRecord(selfKey, myPid, selfStat[1], "main", TARGET_PACKAGE, "self", (int) selfStat[2]);
                selfRec.firstSampleIndex = sampleCount;
                selfRec.firstSeenElapsedMs = elapsedMs;
                selfRec.seenAtStart = atStart;
                selfRec.firstVmRssKiB = selfStatus.vmRss;
                selfRec.firstCpuTicks = selfStat[0];
                records.put(selfKey, selfRec);
            }
            selfRec.uid = selfStatus.uid;
            selfRec.lastSampleIndex = sampleCount;
            selfRec.lastSeenElapsedMs = elapsedMs;
            if (atEnd) selfRec.seenAtEnd = true;
            selfRec.endVmRssKiB = selfStatus.vmRss;
            selfRec.peakSampledVmRssKiB = Math.max(selfRec.peakSampledVmRssKiB, selfStatus.vmRss);
            if (selfStatus.vmHwm > 0L) {
                selfRec.peakVmHwmKiB = Math.max(selfRec.peakVmHwmKiB, selfStatus.vmHwm);
            }
            selfRec.lastCpuTicks = selfStat[0];
        }

        // Sample WebView renderer processes and other app processes via /proc using direct shell commands
        String psOut = runShell("ps -A -o USER,PID,PPID,RSS,NAME");
        if (psOut.isEmpty()) psOut = runShell("ps -A");
        int userCol = 0, pidCol = 1, ppidCol = 2, rssCol = 3, nameCol = 4;
        int rendererFoundHere = 0;
        final List<int[]> matchedPids = new ArrayList<>();
        final List<String[]> matchedMeta = new ArrayList<>();
        for (String rawLine : psOut.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            String[] cols = line.split("\\s+");
            if (cols.length >= 2 && ("USER".equalsIgnoreCase(cols[0]) || "PID".equalsIgnoreCase(cols[0]))) {
                for (int c = 0; c < cols.length; c++) {
                    if ("USER".equalsIgnoreCase(cols[c])) userCol = c;
                    else if ("PID".equalsIgnoreCase(cols[c])) pidCol = c;
                    else if ("PPID".equalsIgnoreCase(cols[c])) ppidCol = c;
                    else if ("RSS".equalsIgnoreCase(cols[c])) rssCol = c;
                    else if ("NAME".equalsIgnoreCase(cols[c]) || "CMD".equalsIgnoreCase(cols[c])) nameCol = c;
                }
                continue;
            }
            if (cols.length <= Math.max(pidCol, nameCol)) continue;
            String colName = (nameCol >= 0 && nameCol < cols.length) ? cols[nameCol] : cols[cols.length - 1];
            boolean isRenderer = line.contains("sandboxed_process") || line.contains("SandboxedProcessService");
            boolean isAppMain = (colName.equals(TARGET_PACKAGE) || colName.startsWith(TARGET_PACKAGE + ":")) && !isRenderer;
            if (!isRenderer && !isAppMain) continue;
            int pid;
            int ppid = -1;
            long psRss = -1L;
            try {
                pid = Integer.parseInt(cols[pidCol]);
                if (ppidCol >= 0 && ppidCol < cols.length) ppid = Integer.parseInt(cols[ppidCol]);
                if (rssCol >= 0 && rssCol < cols.length) psRss = Long.parseLong(cols[rssCol]);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (pid == myPid && isAppMain) continue;
            String user = userCol >= 0 && userCol < cols.length ? cols[userCol] : "";
            String procName = (nameCol >= 0 && nameCol < cols.length) ? cols[nameCol] : cols[cols.length - 1];
            String role = isRenderer ? "webview-renderer" : "app-secondary";
            matchedPids.add(new int[] { pid, ppid, isRenderer ? 1 : 0 });
            matchedMeta.add(new String[] { user, procName, role, Long.toString(psRss) });
        }
        for (int i = 0; i < matchedPids.size(); i++) {
            int[] ids = matchedPids.get(i);
            String[] meta = matchedMeta.get(i);
            int pid = ids[0], ppid = ids[1];
            boolean isRenderer = ids[2] == 1;
            long psRss = Long.parseLong(meta[3]);
            String statStr = runShell("cat /proc/" + pid + "/stat").trim();
            String statusStr = runShell("cat /proc/" + pid + "/status");
            long[] statParsed = parseProcStat(statStr);
            StatusParsed statusParsed = parseProcStatus(statusStr);
            if (statParsed == null) {
                if (isRenderer && !hasRecordedPid(pid)) {
                    String procAlive = runShell("ls -d /proc/" + pid);
                    if (procAlive.contains("/proc/" + pid)) {
                        unreadableRendererObserved = true;
                    }
                }
                continue;
            }
            long effectiveRss = Math.max(psRss, statusParsed.vmRss);
            if (effectiveRss <= 0L) {
                if (isRenderer && !hasRecordedPid(pid)) {
                    String procAlive = runShell("ls -d /proc/" + pid);
                    if (procAlive.contains("/proc/" + pid)) {
                        unreadableRendererObserved = true;
                    }
                }
                continue;
            }
            if (isRenderer) rendererFoundHere++;
            sampleRssSumKiB += effectiveRss;
            sampleRssSumKiBValidCount++;
            String key = pid + ":" + statParsed[1];
            ProcessRecord rec = records.get(key);
            if (rec == null) {
                String cmdStr = runShell("cat /proc/" + pid + "/cmdline").replace('\0', ' ').trim();
                String resolvedName = !cmdStr.isEmpty() ? cmdStr : meta[1];
                rec = new ProcessRecord(key, pid, statParsed[1], meta[2], resolvedName, meta[0], (int) statParsed[2]);
                rec.firstSampleIndex = sampleCount;
                rec.firstSeenElapsedMs = elapsedMs;
                rec.seenAtStart = atStart;
                rec.firstVmRssKiB = effectiveRss;
                rec.firstCpuTicks = statParsed[0];
                records.put(key, rec);
            }
            if (rec.ppid <= 0) rec.ppid = ppid;
            rec.uid = statusParsed.uid;
            rec.lastSampleIndex = sampleCount;
            rec.lastSeenElapsedMs = elapsedMs;
            if (atEnd) rec.seenAtEnd = true;
            rec.endVmRssKiB = effectiveRss;
            rec.peakSampledVmRssKiB = Math.max(rec.peakSampledVmRssKiB, effectiveRss);
            if (statusParsed.vmHwm > 0L) {
                rec.peakVmHwmKiB = Math.max(rec.peakVmHwmKiB, statusParsed.vmHwm);
            }
            rec.lastCpuTicks = statParsed[0];
        }
        if (rendererFoundHere > 0) rendererSamples++;
        if (sampleRssSumKiBValidCount > 0) {
            concurrentSumRssPeakKiB = Math.max(concurrentSumRssPeakKiB, sampleRssSumKiB);
            concurrentSumRssEndKiB = sampleRssSumKiB;
        }
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        try {
            worker.join(3000L);
        } catch (InterruptedException ignored) {}
        sampleOnce(false, true);
        gcAfter = readGcStats();
    }

    synchronized JSONObject toJson() throws Exception {
        close();
        if (sizeTarget instanceof SingleDbTarget) {
            SingleDbTarget target = (SingleDbTarget) sizeTarget;
            if (target.coldCreate && (!target.observedDb || dbPeakBytes <= 0L)) {
                dbSizeMissingSamples++;
                dbSizeMissingReason = "COLD_CREATE_DB_NEVER_OBSERVED";
            }
        }
        List<ProcessRecord> mainList = new ArrayList<>();
        List<ProcessRecord> rendererList = new ArrayList<>();
        for (ProcessRecord rec : records.values()) {
            if ("main".equals(rec.role) || "app-secondary".equals(rec.role)) mainList.add(rec);
            else rendererList.add(rec);
        }
        boolean multipleRenderers = rendererList.size() > 1;
        long mainMaxKiB = -1L;
        long rendererSinglePidMaxKiB = -1L;
        boolean anyPidOver512MiB = false;
        double mainTotalCpuMs = 0.0d;
        boolean mainCpuOk = !mainList.isEmpty();
        long upperBoundSumKiB = 0L;
        boolean hasAnyPeakForSum = false;
        JSONArray mainJson = new JSONArray();
        for (ProcessRecord rec : mainList) {
            mainJson.put(rec.toJson(sampleCount, multipleRenderers));
            mainMaxKiB = Math.max(mainMaxKiB, rec.effectivePeakKiB());
            if (rec.effectivePeakKiB() > 0L) {
                upperBoundSumKiB += rec.effectivePeakKiB();
                hasAnyPeakForSum = true;
            }
            if (rec.effectivePeakKiB() > LIMIT_512_MIB_KIB) anyPidOver512MiB = true;
            if (rec.cpuAvailable()) mainTotalCpuMs += rec.cpuDeltaMs();
            else mainCpuOk = false;
        }
        double rendererTotalCpuMs = 0.0d;
        boolean rendererCpuAllComplete = !rendererList.isEmpty();
        boolean anyRendererExited = false;
        JSONArray rendererJson = new JSONArray();
        for (ProcessRecord rec : rendererList) {
            JSONObject obj = rec.toJson(sampleCount, multipleRenderers);
            rendererJson.put(obj);
            rendererSinglePidMaxKiB = Math.max(rendererSinglePidMaxKiB, rec.effectivePeakKiB());
            if (rec.effectivePeakKiB() > 0L) {
                upperBoundSumKiB += rec.effectivePeakKiB();
                hasAnyPeakForSum = true;
            }
            if (rec.effectivePeakKiB() > LIMIT_512_MIB_KIB) anyPidOver512MiB = true;
            if (obj.getBoolean("exited")) anyRendererExited = true;
            if (rec.cpuAvailable()) rendererTotalCpuMs += rec.cpuDeltaMs();
            else rendererCpuAllComplete = false;
        }

        String rendererMissingReason = null;
        if (expectWebViewRenderer && rendererList.isEmpty()) {
            rendererMissingReason = "NO_WEBVIEW_RENDERER_OBSERVED";
        } else if (unreadableRendererObserved) {
            rendererMissingReason = "RENDERER_PROC_UNREADABLE_GAP";
        }

        JSONObject gcDelta = new JSONObject();
        for (String key : gcBefore.keySet()) {
            String bStr = gcBefore.get(key);
            String aStr = gcAfter.get(key);
            if (bStr != null && aStr != null) {
                try {
                    gcDelta.put(key, Long.parseLong(aStr) - Long.parseLong(bStr));
                } catch (NumberFormatException ignored) {}
            }
        }

        return new JSONObject()
                .put("myPid", myPid)
                .put("sampleIntervalMs", SAMPLE_INTERVAL_MS)
                .put("sampleCount", sampleCount)
                .put("rendererSampleCount", rendererSamples)
                .put("expectWebViewRenderer", expectWebViewRenderer)
                .put("perPidLimitKiB", LIMIT_512_MIB_KIB)
                .put("mainMaxEffectiveKiB", mainMaxKiB >= 0 ? mainMaxKiB : JSONObject.NULL)
                .put("rendererSinglePidMaxEffectiveKiB", rendererSinglePidMaxKiB >= 0 ? rendererSinglePidMaxKiB : JSONObject.NULL)
                .put("upperBoundSumKiB", hasAnyPeakForSum ? upperBoundSumKiB : JSONObject.NULL)
                .put("concurrentSumRssPeakKiB", concurrentSumRssPeakKiB >= 0 ? concurrentSumRssPeakKiB : JSONObject.NULL)
                .put("concurrentSumRssEndKiB", concurrentSumRssEndKiB >= 0 ? concurrentSumRssEndKiB : JSONObject.NULL)
                .put("anySinglePidOver512MiB", anyPidOver512MiB)
                .put("mainCpuDeltaMs", mainCpuOk ? mainTotalCpuMs : JSONObject.NULL)
                .put("rendererCpuDeltaMsSum", !rendererList.isEmpty() ? rendererTotalCpuMs : JSONObject.NULL)
                .put("rendererCpuComplete", rendererCpuAllComplete)
                .put("rendererSwitched", multipleRenderers)
                .put("anyRendererExited", anyRendererExited)
                .put("rendererLifecycleGap", rendererMissingReason != null)
                .put("rendererMissingReason", rendererMissingReason == null ? JSONObject.NULL : rendererMissingReason)
                .put("mainProcesses", mainJson)
                .put("rendererProcesses", rendererJson)
                .put("javaHeapPeakBytes", javaHeapPeakBytes)
                .put("nativeHeapPeakBytes", nativeHeapPeakBytes)
                .put("gcBefore", new JSONObject(gcBefore))
                .put("gcAfter", new JSONObject(gcAfter))
                .put("gcDelta", gcDelta)
                .put("sizePeakScope", sizeTarget != null ? sizeTarget.scopeLabel() : "no-db-target")
                .put("dbStartBytes", dbStartBytes >= 0 ? dbStartBytes : JSONObject.NULL)
                .put("walStartBytes", walStartBytes >= 0 ? walStartBytes : JSONObject.NULL)
                .put("dbEndBytes", dbEndBytes >= 0 ? dbEndBytes : JSONObject.NULL)
                .put("walEndBytes", walEndBytes >= 0 ? walEndBytes : JSONObject.NULL)
                .put("dbPeakSampledBytes", dbPeakBytes >= 0 ? dbPeakBytes : JSONObject.NULL)
                .put("walPeakSampledBytes", walPeakBytes >= 0 ? walPeakBytes : JSONObject.NULL)
                .put("dbFileCountEnd", dbFileCountEnd >= 0 ? dbFileCountEnd : JSONObject.NULL)
                .put("dbSizeSamples", dbSizeSamples)
                .put("dbSizeMissingSamples", dbSizeMissingSamples)
                .put("dbSizeMissingReason", dbSizeMissingReason == null ? JSONObject.NULL : dbSizeMissingReason);
    }
}
