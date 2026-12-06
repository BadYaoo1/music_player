package com.pclplayer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 多线程分片下载器，机制参考 PCL 的下载模块：
 * <ol>
 *   <li><b>单文件 Range 分片 + 多连接并行</b>：同一个文件切成若干段，每段一条独立连接，
 *       单连接被限速时能叠加带宽；</li>
 *   <li><b>动态切分</b>：线程空闲时从"剩余最多"的段尾部切 40% 出来给空闲线程，
 *       剩余不足 2×256KB 时不再切，避免碎切反而变慢；</li>
 *   <li><b>多源容灾</b>：一个源失败自动换下一个，分片进度写在 {@code .part.meta} 里，
 *       换源后同尺寸的进度可直接续传；</li>
 *   <li><b>完成校验</b>：按 Content-Length（可选 SHA-256）校验，对不上即报错，敢开多线程；</li>
 *   <li><b>进度节流</b>：进度回调最多 100ms 一次，避免刷 UI 抢 CPU；</li>
 *   <li><b>特定域名单连接</b>：GitHub 直连、bmclapi、optifine 等源站对分片不友好，自动关掉分片。</li>
 * </ol>
 */
public final class MultiThreadDownloader {

    private MultiThreadDownloader() {}

    /** 最小分片 256KB：小于它再切只会增加连接开销 */
    private static final int MIN_SEGMENT = 256 * 1024;
    /** 进度回调最小间隔 */
    private static final long PROGRESS_INTERVAL_MS = 100;
    /** 对 Range 分片不友好的源站（命中则走单连接） */
    private static final String[] NO_MULTI_HOSTS = {
            "github.com", "objects.githubusercontent.com", "codeload.github.com",
            "bmclapi2.bangbang93.com", "optifine.net"
    };

    /** 单个分片 */
    private static final class Seg {
        final long start;
        volatile long end;   // 含端点
        volatile long pos;   // 下一个待写字节

        Seg(long start, long end) {
            this.start = start;
            this.end = end;
            this.pos = start;
        }

        long remaining() { return end - pos + 1; }
    }

    /** 探测结果 */
    private static final class Probe {
        long total = -1;
        boolean rangeOk = false;
        boolean multi = true;
    }

    /**
     * 下载文件（阻塞方法，请放后台线程）。
     *
     * @param target   最终文件
     * @param headers 额外请求头（如 Referer / Cookie），可为 null
     * @param sha256  期望的 SHA-256（小写 hex），为 null 只校验大小
     * @param progress 0..1 进度回调，可为 null
     * @param urls    下载源，按顺序尝试（同一份文件的不同镜像）
     */
    public static void download(File target, Map<String, String> headers, String sha256,
                                Consumer<Double> progress, String... urls) throws Exception {
        downloadWithThreads(target, headers, sha256, 0, progress, urls);
    }

    /**
     * 同上，可指定最大连接数。
     *
     * @param maxThreads 0 = 按 CPU 核数自适应；对分片敏感的服务端可传 2~4
     */
    public static void downloadWithThreads(File target, Map<String, String> headers, String sha256,
                                           int maxThreads, Consumer<Double> progress,
                                           String... urls) throws Exception {
        if (urls == null || urls.length == 0) throw new IllegalArgumentException("没有可用的下载源");
        File dir = target.getParentFile();
        if (dir != null && !dir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File part = new File(dir, target.getName() + ".part");
        File meta = new File(dir, target.getName() + ".part.meta");
        StringBuilder errors = new StringBuilder();
        for (int i = 0; i < urls.length; i++) {
            try {
                System.out.println("[download] 源 " + (i + 1) + "/" + urls.length + "：" + urls[i]);
                fetch(urls[i], part, meta, headers, progress, maxThreads);
                if (sha256 != null && !sha256.isEmpty()) {
                    String actual = sha256Of(part);
                    if (!actual.equalsIgnoreCase(sha256)) {
                        throw new Exception("SHA-256 校验失败（期望 " + sha256 + "，实际 " + actual + "）");
                    }
                }
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                //noinspection ResultOfMethodCallIgnored
                meta.delete();
                if (progress != null) progress.accept(1.0);
                return;
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                System.out.println("[download] 源 " + (i + 1) + " 失败：" + msg);
                errors.append("源").append(i + 1).append("（").append(hostOf(urls[i])).append("）：")
                        .append(msg).append("；\n");
            }
        }
        throw new Exception("所有下载源都失败：\n" + errors);
    }

    // ==================== 探测 ====================

    private static Probe probe(String url, Map<String, String> headers) throws Exception {
        Probe p = new Probe();
        HttpURLConnection c = open(url, headers);
        try {
            c.setRequestProperty("Range", "bytes=0-0");
            int code = c.getResponseCode();
            String cr = c.getHeaderField("Content-Range");
            if (code == 206 && cr != null && cr.contains("/")) {
                p.rangeOk = true;
                p.total = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
            } else if (code == 200) {
                p.total = c.getContentLengthLong();
            } else {
                throw new Exception("探测失败 HTTP " + code);
            }
            try (InputStream in = c.getInputStream()) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            p.multi = multiAllowed(url);
        } finally {
            c.disconnect();
        }
        if (p.total <= 0) throw new Exception("无法获知文件大小");
        return p;
    }

    // ==================== 主流程 ====================

    private static void fetch(String url, File part, File meta,
                              Map<String, String> headers, Consumer<Double> progress,
                              int maxThreads) throws Exception {
        Probe p = probe(url, headers);
        System.out.println("[download] 大小=" + p.total + " 支持分片=" + p.rangeOk + " 允许多连接=" + p.multi);
        if (!p.rangeOk || !p.multi) {
            //noinspection ResultOfMethodCallIgnored
            meta.delete();
            fetchSingle(url, part, headers, p.total, progress);
            return;
        }
        List<Seg> segs = loadSegments(meta, part, p.total);
        if (segs == null) {
            segs = split(p.total, threadsOf(maxThreads));
            saveMeta(meta, segs);
        }
        fetchRange(url, part, meta, segs, p.total, headers, progress, maxThreads);
    }

    private static int threadsOf(int maxThreads) {
        if (maxThreads > 0) return Math.min(8, maxThreads);
        return defaultThreads();
    }

    private static int defaultThreads() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(8, cores));
    }

    private static List<Seg> split(long total, int threads) {
        List<Seg> list = new ArrayList<>();
        int count = (int) Math.max(1, Math.min(threads * 4L, total / MIN_SEGMENT));
        long size = Math.max(MIN_SEGMENT, (total + count - 1) / count);
        long pos = 0;
        while (pos < total) {
            long end = Math.min(total - 1, pos + size - 1);
            list.add(new Seg(pos, end));
            pos = end + 1;
        }
        return list;
    }

    private static void fetchRange(String url, File part, File meta, List<Seg> segs, long total,
                                   Map<String, String> headers, Consumer<Double> progress,
                                   int maxThreads) throws Exception {
        List<Seg> alive = Collections.synchronizedList(new ArrayList<>(segs));
        ConcurrentLinkedQueue<Seg> queue = new ConcurrentLinkedQueue<>();
        AtomicLong done = new AtomicLong(0);
        for (Seg s : segs) {
            done.addAndGet(s.pos - s.start);
            if (s.remaining() > 0) queue.add(s);
        }
        int threads = threadsOf(maxThreads);
        try (FileChannel ch = FileChannel.open(part.toPath(), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE)) {
            ch.truncate(total);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    while (true) {
                        Seg s = queue.poll();
                        if (s == null) {
                            s = steal(alive);
                            if (s == null) {
                                if (done.get() >= total) return;
                                // 只剩别的线程手上不足 256KB 的尾段，稍等它们写完
                                try {
                                    Thread.sleep(2);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                                continue;
                            }
                        }
                        try {
                            // 单个分片最多重试 3 次：慢链路偶发读超时不必整源重来
                            int attempt = 0;
                            while (true) {
                                try {
                                    pull(url, headers, ch, s, done, progress, total);
                                    break;
                                } catch (Exception e) {
                                    if (++attempt >= 3) throw e;
                                    Thread.sleep(300L * attempt);
                                }
                            }
                        } catch (Exception e) {
                            throw new RuntimeException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
                        } finally {
                            saveMeta(meta, alive);
                        }
                    }
                }));
            }
            pool.shutdown();
            Exception failure = null;
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    if (failure == null) failure = new Exception("分片下载失败：" + cause.getMessage(), cause);
                }
            }
            pool.awaitTermination(5, TimeUnit.SECONDS);
            saveMeta(meta, alive);
            if (failure != null) throw failure;
            if (done.get() < total) {
                throw new Exception("下载不完整（" + done.get() + "/" + total + " 字节）");
            }
        }
    }

    /** 从剩余最多的段尾部切 40% 出来（PCL 的动态分片策略） */
    private static Seg steal(List<Seg> alive) {
        synchronized (alive) {
            Seg best = null;
            for (Seg s : alive) {
                if (s.remaining() < 2L * MIN_SEGMENT) continue;
                if (best == null || s.remaining() > best.remaining()) best = s;
            }
            if (best == null) return null;
            long cut = (long) (best.remaining() * 0.4);
            if (cut < MIN_SEGMENT) return null;
            long newStart = best.end - cut + 1;
            Seg ns = new Seg(newStart, best.end);
            best.end = newStart - 1;
            alive.add(ns);
            return ns;
        }
    }

    /** 拉一个分片（可被 steal 缩短 end，边下边推进 pos） */
    private static void pull(String url, Map<String, String> headers, FileChannel ch, Seg s,
                             AtomicLong done, Consumer<Double> progress, long total) throws Exception {
        if (s.pos > s.end) return;
        HttpURLConnection c = open(url, headers);
        try {
            long from = s.pos;
            c.setRequestProperty("Range", "bytes=" + from + "-" + s.end);
            int code = c.getResponseCode();
            if (code != 206 && !(code == 200 && from == 0)) throw new Exception("HTTP " + code);
            try (InputStream in = new BufferedInputStream(c.getInputStream())) {
                byte[] buf = new byte[64 * 1024];
                long pos = from;
                long lastReport = 0;
                int len;
                while ((len = in.read(buf)) > 0) {
                    if (pos > s.end) break;
                    int writeLen = (int) Math.min(len, s.end - pos + 1);
                    ByteBuffer bb = ByteBuffer.wrap(buf, 0, writeLen);
                    long w = pos;
                    while (bb.hasRemaining()) w += ch.write(bb, w);
                    pos += writeLen;
                    s.pos = pos;
                    done.addAndGet(writeLen);
                    long now = System.currentTimeMillis();
                    if (progress != null && now - lastReport >= PROGRESS_INTERVAL_MS) {
                        lastReport = now;
                        progress.accept(Math.min(0.99, done.get() / (double) total));
                    }
                }
            }
        } finally {
            c.disconnect();
        }
    }

    /** 不支持分片的源：单连接整文件下载 */
    private static void fetchSingle(String url, File part, Map<String, String> headers, long total,
                                    Consumer<Double> progress) throws Exception {
        HttpURLConnection c = open(url, headers);
        try (InputStream in = new BufferedInputStream(c.getInputStream());
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part.toPath(),
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                     StandardOpenOption.TRUNCATE_EXISTING))) {
            byte[] buf = new byte[64 * 1024];
            long read = 0;
            long lastReport = 0;
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
                read += len;
                long now = System.currentTimeMillis();
                if (progress != null && total > 0 && now - lastReport >= PROGRESS_INTERVAL_MS) {
                    lastReport = now;
                    progress.accept(Math.min(0.99, read / (double) total));
                }
            }
        } finally {
            c.disconnect();
        }
    }

    // ==================== 续传元数据 ====================

    private static void saveMeta(File meta, List<Seg> alive) {
        synchronized (alive) {
            StringBuilder sb = new StringBuilder();
            for (Seg s : alive) {
                sb.append(s.start).append(',').append(s.end).append(',').append(s.pos).append('\n');
            }
            try {
                Files.writeString(meta.toPath(), sb.toString());
            } catch (Exception ignore) {
                // 元数据只用于续传，写失败不影响本次下载
            }
        }
    }

    /** 同尺寸且分段连续时才复用，否则返回 null 重新分片 */
    private static List<Seg> loadSegments(File meta, File part, long total) {
        if (!part.isFile() || !meta.isFile()) return null;
        try {
            List<Seg> list = new ArrayList<>();
            for (String line : Files.readAllLines(meta.toPath())) {
                String[] a = line.split(",");
                if (a.length != 3) return null;
                Seg s = new Seg(Long.parseLong(a[0]), Long.parseLong(a[1]));
                long p = Long.parseLong(a[2]);
                s.pos = Math.min(Math.max(p, s.start), s.end + 1);
                list.add(s);
            }
            if (list.isEmpty()) return null;
            long expect = 0;
            for (Seg s : list) {
                if (s.start != expect) return null;
                expect = s.end + 1;
            }
            return expect == total ? list : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 工具 ====================

    private static HttpURLConnection open(String url, Map<String, String> headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(120000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 PlainBMusicPlayer");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        return c;
    }

    private static boolean multiAllowed(String url) {
        String host;
        try {
            host = URI.create(url).getHost();
        } catch (Exception e) {
            return false;
        }
        if (host == null) return false;
        host = host.toLowerCase(Locale.ROOT);
        for (String bad : NO_MULTI_HOSTS) {
            if (host.equals(bad) || host.endsWith("." + bad)) return false;
        }
        return true;
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String sha256Of(File file) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file.toPath())) {
            byte[] buf = new byte[256 * 1024];
            int len;
            while ((len = in.read(buf)) > 0) md.update(buf, 0, len);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
