package com.az3.reactorwall;

/**
 * 构建变体开关。**源码里这一份是 self（自用版）的真源**，
 * build.sh --flavor store 时会把本文件 sed 成 {@code false} 的一份副本放进 build/gen，
 * 并从 sources.txt 里排除本文件，避免重复类。
 *
 * <p>之所以用编译期常量而不是运行时读配置：系统音频通道相关的方法/权限
 * 在商店包（CAPTURE_AUDIO_OUTPUT 已从清单删除）里必须连入口都不存在，
 * 否则点了只会得到一个永远失败的按钮。
 */
final class BuildFlags {

    /**
     * 是否包含「整机混音 / 录屏采集」两条系统音频通道。
     * <ul>
     *   <li>true：自用版。依赖 CAPTURE_AUDIO_OUTPUT（需 priv-app）与 MediaProjection。</li>
     *   <li>false：商店版。清单里的相关权限一并删除，② 区只留「麦克风 / 本地音乐」。</li>
     * </ul>
     */
    static final boolean ENABLE_SYSTEM_AUDIO = true;

    private BuildFlags() {
    }
}
