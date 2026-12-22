package com.tvbox.app.domain

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * 硬解崩溃后的自愈开关。
 *
 * 实测（小米电视 115，MTK/MStar 方案）：H.264 走的是 OMX.MS.AVC.Decoder，
 * 1080p High profile 的采集站片源会偶发 ERROR_CODE_DECODING_FAILED ——
 * 不是每次，同一部片同一条线第二次就好好的。也就是说这是硬解本身的毛病，不是线路的毛病。
 *
 * media3 的 setEnableDecoderFallback(true) 只在「解码器初始化失败」时才试下一个解码器，
 * 播着播着崩掉属于致命错误。之前我们把它交给播放管家 → 判定"线路坏了" → 换线重新 prepare + seek，
 * 用户看到的就是卡一下、跳一下、位置还退了两秒。别人家的播放器不会因为一次解码抖动就换线。
 *
 * 这里提供一个"只认软解"的选择器：视频轨只挑 c2.android.* / OMX.google.*，
 * 崩溃后用它在同一条线路、同一个进度重建播放器，播下去。
 * 音频轨保持原样 —— 这台机器 AC3/EAC3 只有 OMX.MS.* 硬解能放，硬塞软解会直接没声音。
 */
@OptIn(UnstableApi::class)
object PlayerDecoder {

    val softwareVideoOnly: MediaCodecSelector =
        MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
            if (!mimeType.startsWith("video/")) {
                all
            } else {
                val software = all.filter { info ->
                    info.name.startsWith("c2.android.") || info.name.startsWith("OMX.google.")
                }
                software.ifEmpty { all }
            }
        }

    /** 判断这次播放错误是不是"解码器自己出错"，这类错误换线没用，换解码器才有用。 */
    fun isDecoderFault(errorCode: Int): Boolean =
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
}
