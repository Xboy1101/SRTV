package com.github.tvbox.osc.util;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 播放器兼容档位与老旧设备自动降级决策（纯逻辑，不依赖 Android）。
 *
 * <p>老旧电视/盒子常见问题：
 * <ul>
 *   <li>TextureView 绑定硬解输出黑屏 → 默认改用 SurfaceView</li>
 *   <li>Exo 硬解不支持特定 Profile/H.265/音轨 → 启用 NextLib FFmpeg 软解回退与软解档</li>
 *   <li>极老芯片仅厂商原厂 MediaPlayer 集成了闭源硬解 → 兜底切到系统播放器</li>
 * </ul>
 */
public final class PlaybackCompatProfile {

    /** 系统原生 AndroidMediaPlayer */
    /** IJK（FFmpeg 软解，兜底内核） */
    public static final int PLAYER_IJK = 1;

    public static final int PLAYER_SYSTEM = 0;
    /** Media3 ExoPlayer（硬解优先，硬解失败自动回退系统/FFmpeg 软解） */
    public static final int PLAYER_EXO_HW = 2;
    /** Media3 ExoPlayer（FFmpeg 扩展软解优先，用于规避老芯片硬解花屏/黑屏） */
    public static final int PLAYER_EXO_SW = 4;

    /** TextureView 渲染 */
    public static final int RENDER_TEXTURE = 0;
    /** SurfaceView 渲染（Android TV 硬解直出推荐默认） */
    public static final int RENDER_SURFACE = 1;

    /**
     * Exo 扩展渲染器模式，数值与 Media3 DefaultRenderersFactory 的
     * EXTENSION_RENDERER_MODE_* 一致（本类保持纯逻辑、不依赖 Media3，故在此镜像常量）。
     */
    /** 不指定：按播放器档位决定（HW=ON 硬解优先，SW=PREFER 软解优先） */
    public static final int EXT_MODE_DEFAULT = -1;
    /** 纯核心渲染器（纯 MediaCodec 硬解，FFmpeg 扩展禁用） */
    public static final int EXT_MODE_OFF = 0;
    /** 核心优先、扩展兜底 */
    public static final int EXT_MODE_ON = 1;
    /** 扩展优先 */
    public static final int EXT_MODE_PREFER = 2;

    public static final class Mode {
        public final int playerType;
        public final int renderType;
        /** Exo 扩展渲染器模式，EXT_MODE_DEFAULT 表示按档位决定 */
        public final int extensionMode;
        /** IJK 解码档名称（如「软解码」），null 表示用当前配置 */
        public final String ijkCodec;

        public Mode(int playerType, int renderType) {
            this(playerType, renderType, EXT_MODE_DEFAULT, null);
        }

        public Mode(int playerType, int renderType, int extensionMode, String ijkCodec) {
            this.playerType = playerType;
            this.renderType = renderType;
            this.extensionMode = extensionMode;
            this.ijkCodec = ijkCodec;
        }

        public String key() {
            return modeKey(playerType, renderType, extensionMode, ijkCodec);
        }

        public String displayLabel() {
            return label(this);
        }
    }

    /**
     * 自动降级阶梯顺序：硬解优先 → 纯硬解（排除 FFmpeg 扩展干扰）→ 换渲染面 →
     * IJK 软解（至少能出画面；IJK 硬解在部分盒子上灰屏且首帧/位置检测查不出来，
     * 故不设 IJK 硬解档）→ Exo 软解 → 系统播放器。
     * 兼容基础层重选在 ExoMediaPlayer 轨道选择里完成，不占阶梯档位。
     */
    private static final List<Mode> FALLBACK_LADDER = Arrays.asList(
            new Mode(PLAYER_EXO_HW, RENDER_SURFACE, EXT_MODE_ON, null),
            new Mode(PLAYER_EXO_HW, RENDER_SURFACE, EXT_MODE_OFF, null),
            new Mode(PLAYER_EXO_HW, RENDER_TEXTURE, EXT_MODE_ON, null),
            new Mode(PLAYER_IJK, RENDER_SURFACE, EXT_MODE_DEFAULT, "软解码"),
            new Mode(PLAYER_EXO_SW, RENDER_SURFACE, EXT_MODE_PREFER, null),
            new Mode(PLAYER_SYSTEM, RENDER_SURFACE)
    );

    private PlaybackCompatProfile() {
    }

    public static String modeKey(int playerType, int renderType) {
        return modeKey(playerType, renderType, EXT_MODE_DEFAULT, null);
    }

    public static String modeKey(int playerType, int renderType, int extensionMode, String ijkCodec) {
        int pt = normalizePlayerType(playerType);
        int ext = extensionMode;
        // 未显式指定扩展模式时，按档位归一化，避免同一实际模式出现两个 key
        if (ext == EXT_MODE_DEFAULT) {
            if (pt == PLAYER_EXO_HW) ext = EXT_MODE_ON;
            else if (pt == PLAYER_EXO_SW) ext = EXT_MODE_PREFER;
        }
        String ijk = (pt == PLAYER_IJK && ijkCodec != null && !ijkCodec.isEmpty()) ? ijkCodec : "";
        return pt + ":" + normalizeRenderType(renderType) + ":" + ext + ":" + ijk;
    }

    /** 将历史失效值（阿里=3）和未知值收敛为当前实际可用内核（IJK=1 与外部播放器 10/11/12/13 保留） */
    public static int normalizePlayerType(int playerType) {
        if (playerType >= 10 && playerType <= 13) return playerType;
        if (playerType == PLAYER_IJK) return PLAYER_IJK;
        if (playerType == PLAYER_SYSTEM || playerType == PLAYER_EXO_HW || playerType == PLAYER_EXO_SW) {
            return playerType;
        }
        return PLAYER_EXO_HW;
    }

    public static int normalizeRenderType(int renderType) {
        return renderType == RENDER_TEXTURE ? RENDER_TEXTURE : RENDER_SURFACE;
    }

    /** 是否属于内置播放器（非外部调用的 MX / Reex / Kodi / VLC） */
    public static boolean isBuiltInPlayer(int playerType) {
        return playerType < 10;
    }

    /**
     * 判断 Media3 PlaybackException 错误码或异常消息是否属于解码/渲染/音轨兼容问题。
     *
     * <p>网络 IO / HTTP 错误码在 2000-2999 段，属于片源问题，不应触发内核降级。
     */
    public static boolean isCompatibilityError(int errorCode, String errorMessage) {
        // Parsing(3001-3004) 属于容器/清单/片源问题，不是硬解兼容问题：
        // 特别是 3003 应先走 Exo progressive 重试，不能被提前分流到内核降级。
        // Decoder(4001-4999)、AudioTrack(5001-5999)、Frame processing(7000-7099)
        // 则有明确的设备解码/渲染兼容含义。
        if (errorCode >= 3001 && errorCode <= 3004) {
            return false;
        }
        if ((errorCode >= 4001 && errorCode <= 4999)
                || (errorCode >= 5001 && errorCode <= 5999)
                || (errorCode >= 7000 && errorCode <= 7099)) {
            return true;
        }
        if (errorCode >= 2000 && errorCode <= 2999) {
            return false;
        }
        if (errorMessage == null || errorMessage.isEmpty()) {
            return false;
        }
        String lower = errorMessage.toLowerCase(Locale.ROOT);
        // 只认明确的解码器信号；裸 "codec"/"surface" 太宽，网络/解析错误消息里
        // 出现这两个词也会误判成兼容问题、白白降级内核
        return lower.contains("mediacodec")
                || lower.contains("decoder")
                || lower.contains("decoding")
                || lower.contains("audiotrack")
                || lower.contains("unrecognizedinputformatexception")
                || lower.contains("exceeds_capabilities");
    }

    /** 是否为纯音频侧错误（AudioTrack 段）：画面已出时不应为此降级视频模式 */
    public static boolean isAudioOnlyError(int errorCode) {
        return errorCode >= 5001 && errorCode <= 5999;
    }

    /**
     * 从降级阶梯中选取下一个尚未尝试过的兼容模式。
     *
     * @param currentPlayer 当前播放器类型
     * @param currentRender 当前渲染类型
     * @param triedKeys     本次播放已尝试过的模式 key 集合
     * @param allowSystem   是否允许降级到系统播放器/IJK（DASH/MPD 流应传 false）
     * @return 下一个要尝试的 Mode；若所有可用档位均已试过则返回 null
     */
    public static Mode nextFallback(int currentPlayer, int currentRender, Set<String> triedKeys, boolean allowSystem) {
        return nextFallback(new Mode(currentPlayer, currentRender), triedKeys, allowSystem);
    }

    public static Mode nextFallback(Mode current, Set<String> triedKeys, boolean allowSystem) {
        if (current == null || !isBuiltInPlayer(current.playerType)) {
            return null;
        }
        String curKey = current.key();
        for (Mode candidate : FALLBACK_LADDER) {
            if (!allowSystem && (candidate.playerType == PLAYER_SYSTEM
                    || candidate.playerType == PLAYER_IJK)) {
                continue;
            }
            String key = candidate.key();
            if (key.equals(curKey)) {
                continue;
            }
            if (triedKeys != null && triedKeys.contains(key)) {
                continue;
            }
            return candidate;
        }
        return null;
    }

    public static String label(int playerType, int renderType) {
        return label(new Mode(playerType, renderType));
    }

    public static String label(Mode mode) {
        int pt = normalizePlayerType(mode.playerType);
        int rt = normalizeRenderType(mode.renderType);
        String pName;
        if (pt == 10) {
            pName = "MX";
        } else if (pt == 11) {
            pName = "Reex";
        } else if (pt == 12) {
            pName = "Kodi";
        } else if (pt == 13) {
            pName = "VLC";
        } else if (pt == PLAYER_SYSTEM) {
            pName = "系统播放器";
        } else if (pt == PLAYER_IJK) {
            pName = "IJK" + (mode.ijkCodec != null && !mode.ijkCodec.isEmpty() ? mode.ijkCodec : "");
        } else if (pt == PLAYER_EXO_SW) {
            pName = "Exo软解";
        } else if (mode.extensionMode == EXT_MODE_OFF) {
            pName = "Exo纯硬解";
        } else {
            pName = "Exo";
        }
        String rName = rt == RENDER_SURFACE ? "Surface" : "Texture";
        return pName + "·" + rName;
    }
}
