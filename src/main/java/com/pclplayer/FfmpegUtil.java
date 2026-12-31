package com.pclplayer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * FFmpeg 封装。可执行文件查找顺序：
 * <ol>
 *   <li>安装目录下的 {@code bin/ffmpeg.exe}（打包版；程序可自行下载到这里）</li>
 *   <li>{@code ~/.pcl-player/bin/ffmpeg.exe}（开发环境或安装目录不可写时的落点）</li>
 *   <li>系统 PATH 里的 {@code ffmpeg}</li>
 * </ol>
 * 都不存在时可调用 {@link #download(Consumer)} 从官方推荐的 Windows 构建自动下载并解压。
 */
public final class FfmpegUtil {

    private FfmpegUtil() {}

    /**
     * 下载源，按顺序尝试：
     * 优先国内可直连的 GitHub 加速镜像（BtbN 构建），最后回退官方推荐的 gyan.dev。
     * 换源只需改这个数组；解压逻辑都是取包里的 bin/ffmpeg.exe，与目录结构无关。
     */
    private static final String[] SOURCES = {
            "https://gh-proxy.com/https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip",
            "https://ghfast.top/https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip",
            "https://ghproxy.net/https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip",
            "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip"
    };

    private static volatile String cachedCommand = null;
    private static volatile boolean probed = false;

    // ==================== 可执行文件定位 ====================

    /** 安装目录（打包版才有；开发环境返回 null，避免往源码目录写文件） */
    public static File appDir() {
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            File parent = new File(appPath).getParentFile();
            if (parent != null) return parent;
        }
        return null;
    }

    /** 存放 ffmpeg.exe 的目录：安装目录/bin，不可用时退回 ~/.pcl-player/bin */
    public static File binDir() {
        File appDir = appDir();
        if (appDir != null) {
            File d = new File(appDir, "bin");
            if ((d.isDirectory() || d.mkdirs()) && d.canWrite()) return d;
        }
        File d = new File(System.getProperty("user.home"), ".pcl-player/bin");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** 已经下载/内置的 ffmpeg.exe（没有则 null） */
    public static File bundledExe() {
        File f = new File(binDir(), "ffmpeg.exe");
        return f.isFile() ? f : null;
    }

    /** 实际要执行的命令：内置绝对路径 / "ffmpeg"（PATH）；都没有返回 null */
    public static String command() {
        if (probed) return cachedCommand;
        synchronized (FfmpegUtil.class) {
            if (probed) return cachedCommand;
            File exe = bundledExe();
            if (exe != null) {
                cachedCommand = exe.getAbsolutePath();
            } else if (probe("ffmpeg")) {
                cachedCommand = "ffmpeg";
            } else {
                cachedCommand = null;
            }
            probed = true;
            System.out.println("[ffmpeg] " + (cachedCommand == null ? "未找到" : ("使用 " + cachedCommand)));
            return cachedCommand;
        }
    }

    public static boolean isAvailable() {
        return command() != null;
    }

    /** 下载/删除后重新探测 */
    public static void resetCache() {
        probed = false;
        cachedCommand = null;
    }

    private static boolean probe(String cmd) {
        try {
            Process p = new ProcessBuilder(cmd, "-version").redirectErrorStream(true).start();
            try (InputStream in = p.getInputStream()) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ==================== 自动下载 ====================

    /**
     * 下载 Windows 版 ffmpeg 并解压出 ffmpeg.exe（阻塞方法，请放后台线程）。
     * 走 {@link MultiThreadDownloader}：多连接分片 + 多源容灾 + 断点续传，源列表见 {@link #SOURCES}。
     *
     * @param progress 0..1 进度回调，可为 null
     * @return 下载后的 ffmpeg.exe
     */
    public static File download(Consumer<Double> progress) throws Exception {
        File target = new File(binDir(), "ffmpeg.exe");
        File zip = File.createTempFile("pcl-ffmpeg-", ".zip");
        try {
            // 压缩包几十 MB：下载占总进度的 0~95%，解压占剩下部分
            MultiThreadDownloader.download(zip, null, null,
                    p -> {
                        if (progress != null) progress.accept(Math.min(0.95, p * 0.95));
                    },
                    SOURCES);
            if (progress != null) progress.accept(0.96);

            // 压缩包内路径形如 ffmpeg-7.1-essentials_build/bin/ffmpeg.exe，只取这一个文件
            boolean found = false;
            try (ZipInputStream zis = new ZipInputStream(
                    new BufferedInputStream(Files.newInputStream(zip.toPath())))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName().replace('\\', '/');
                    if (name.endsWith("/bin/ffmpeg.exe")) {
                        Files.copy(zis, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        found = true;
                        break;
                    }
                }
            }
            if (!found) throw new Exception("下载包里没有找到 ffmpeg.exe");
            resetCache();
            if (command() == null) throw new Exception("ffmpeg 下载后无法执行，可能被杀毒软件拦截");
            if (progress != null) progress.accept(1.0);
            System.out.println("[ffmpeg] 已下载到 " + target.getAbsolutePath());
            return target;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }
    }

    // ==================== 转码 ====================

    /**
     * 转成 44.1kHz / 16bit / 立体声 WAV。
     *
     * @return 临时 wav 文件，调用方用完需删除
     */
    public static File toWavStereo(File input) throws Exception {
        String cmd = command();
        if (cmd == null) {
            throw new IllegalStateException("未检测到 ffmpeg，请先在工具箱里点「下载」");
        }
        File out = File.createTempFile("pcl-sep-", ".wav");
        out.deleteOnExit();
        ProcessBuilder pb = new ProcessBuilder(
                cmd, "-y", "-i", input.getAbsolutePath(),
                "-vn", "-ac", "2", "-ar", "44100", "-acodec", "pcm_s16le",
                out.getAbsolutePath());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try (InputStream in = p.getInputStream()) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        if (!p.waitFor(300, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            out.delete();
            throw new Exception("FFmpeg 转码超时（文件过大或已损坏）");
        }
        if (p.exitValue() != 0) {
            out.delete();
            throw new Exception("FFmpeg 转码失败（退出码 " + p.exitValue() + "），请确认文件可正常播放");
        }
        return out;
    }

    /**
     * 按时间区间裁剪音频（秒），输出 44.1k / 16bit / 立体声 WAV。
     * 与转码同一套参数，导出格式统一，后续做人声分离也不用再转。
     */
    public static void trim(File input, double startSec, double endSec, File out) throws Exception {
        String cmd = command();
        if (cmd == null) {
            throw new IllegalStateException("未检测到 ffmpeg，请先在工具箱里点「下载」");
        }
        double start = Math.max(0, startSec);
        double duration = Math.max(0.05, endSec - start);
        ProcessBuilder pb = new ProcessBuilder(
                cmd, "-y",
                "-ss", String.format(java.util.Locale.ROOT, "%.3f", start),
                "-t", String.format(java.util.Locale.ROOT, "%.3f", duration),
                "-i", input.getAbsolutePath(),
                "-vn", "-ac", "2", "-ar", "44100", "-acodec", "pcm_s16le",
                out.getAbsolutePath());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try (InputStream in = p.getInputStream()) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        if (!p.waitFor(300, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new Exception("FFmpeg 裁剪超时（文件过大或已损坏）");
        }
        if (p.exitValue() != 0) {
            throw new Exception("FFmpeg 裁剪失败（退出码 " + p.exitValue() + "）");
        }
    }
}
