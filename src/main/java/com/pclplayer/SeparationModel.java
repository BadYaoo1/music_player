package com.pclplayer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 人声分离模型（ONNX，二分离：人声 + 伴奏）。
 *
 * <p>两类模型：
 * <ul>
 *   <li>UVR MDX-Net：来自 GitHub {@code TRvlvr/model_repo} 的公开模型，复数谱 [1,4,F,T]；</li>
 *   <li>Spleeter 2-stem：来自 HuggingFace {@code csukuangfj/sherpa-onnx-spleeter-2stems}
 *       的转换版本，幅度谱 [2,1,512,1024]，模型只有 39MB，速度最快。</li>
 * </ul>
 * 首次选中时会自动下载到 ~/.pcl-player/models/。</p>
 */
public enum SeparationModel {

    VOC_FT("UVR-MDX-NET-Voc_FT.onnx", "人声 · MDX-NET Voc FT", "默认人声提取", Kind.VOCAL),
    KIM_VOCAL_1("Kim_Vocal_1.onnx", "人声 · Kim Vocal 1", "另一种人声风格", Kind.VOCAL),
    INST_MAIN("UVR-MDX-NET-Inst_Main.onnx", "伴奏 · MDX-NET Inst Main", "极致轻量（52MB），速度最快", Kind.INSTRUMENTAL),
    INST_HQ_3("UVR-MDX-NET-Inst_HQ_3.onnx", "伴奏 · MDX-NET Inst HQ3", "伴奏质量更好，速度慢", Kind.INSTRUMENTAL),
    INST_HQ_4("UVR-MDX-NET-Inst_HQ_4.onnx", "伴奏 · MDX-NET Inst HQ4", "体积略小的高质量伴奏", Kind.INSTRUMENTAL),
    INST_1("UVR-MDX-NET-Inst_1.onnx", "伴奏 · MDX-NET Inst 1", "另一种伴奏风格", Kind.INSTRUMENTAL),
    SPLEETER_2STEM("spleeter_2stems_vocals.onnx", "Spleeter 2-stem", "39MB，速度最快、音质一般", Kind.VOCAL);

    /** 模型输出的是哪一路：人声还是伴奏（另一路用"原音 - 输出"得到） */
    public enum Kind { VOCAL, INSTRUMENTAL }

    /** UVR 官方模型仓库 */
    private static final String UVR_BASE =
            "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/";
    /** GitHub 加速镜像（国内优先，最后直连） */
    private static final String[] GH_MIRRORS = {
            "https://gh-proxy.com/",
            "https://ghfast.top/",
            "https://ghproxy.net/",
            ""
    };
    /** Spleeter 2-stem（sherpa-onnx 的 onnx 转换版）：HF 国内镜像 + 官方站 */
    private static final String[] SPLEETER_URLS = {
            "https://hf-mirror.com/csukuangfj/sherpa-onnx-spleeter-2stems/resolve/main/vocals.onnx",
            "https://huggingface.co/csukuangfj/sherpa-onnx-spleeter-2stems/resolve/main/vocals.onnx"
    };

    private final String fileName;
    private final String displayName;
    private final String description;
    private final Kind kind;

    SeparationModel(String fileName, String displayName, String description, Kind kind) {
        this.fileName = fileName;
        this.displayName = displayName;
        this.description = description;
        this.kind = kind;
    }

    public String fileName() { return fileName; }

    public String displayName() { return displayName; }

    public String description() { return description; }

    public Kind kind() { return kind; }

    /** 下载源列表（按顺序尝试） */
    public List<String> sources() {
        if (this == SPLEETER_2STEM) return Arrays.asList(SPLEETER_URLS);
        List<String> list = new ArrayList<>(GH_MIRRORS.length);
        for (String m : GH_MIRRORS) list.add(m + UVR_BASE + fileName);
        return list;
    }

    /** MDX-Net 固定的 STFT 跳步（采样点），仅频谱域模型使用 */
    public int stftHop() { return 1024; }

    @Override
    public String toString() { return displayName; }
}
