package com.koyshare.transfer

/**
 * Adaptive video resolution, FPS, and JPEG quality controller matching Windows adaptive.py.
 */
data class VideoProfile(
    val name: String,
    val camW: Int,
    val camH: Int,
    val camFps: Int,
    val camQuality: Int,
    val screenW: Int,
    val screenH: Int,
    val screenFps: Int,
    val screenQuality: Int,
    val videoEnabled: Boolean = true,
) {
    val shortLabel: String
        get() = if (!videoEnabled) "Audio Only" else "${camH}p@$camFps"
}

object VideoProfiles {
    val P720_30 = VideoProfile("720p30", 1280, 720, 30, 68, 1280, 720, 15, 62, true)
    val P480_20 = VideoProfile("480p20", 854, 480, 20, 55, 960, 540, 10, 52, true)
    val P360_12 = VideoProfile("360p12", 640, 360, 12, 42, 720, 405, 6, 40, true)
    val P240_6 = VideoProfile("240p6", 320, 240, 6, 32, 480, 270, 4, 32, true)
    val AUDIO_ONLY = VideoProfile("audio_only", 0, 0, 0, 0, 0, 0, 0, 0, false)

    val TIERS: List<VideoProfile> = listOf(P720_30, P480_20, P360_12, P240_6)
    val BY_NAME: Map<String, VideoProfile> = mapOf(
        "720p30" to P720_30,
        "480p20" to P480_20,
        "360p12" to P360_12,
        "240p6" to P240_6,
        "audio_only" to AUDIO_ONLY,
    )
    val VALID_MODES = setOf("auto", "720p30", "480p20", "360p12", "audio_only")
}

class AdaptiveCallController(
    networkMode: String = "local",
    qualityMode: String = "auto",
) {
    val networkMode: String = if (networkMode == "online") "online" else "local"
    var qualityMode: String = if (qualityMode in VideoProfiles.VALID_MODES) qualityMode else "auto"
        private set

    private var goodWindows = 0
    private var tierIdx: Int = 0
    var currentProfile: VideoProfile
        private set

    init {
        if (this.qualityMode != "auto" && this.qualityMode in VideoProfiles.BY_NAME) {
            currentProfile = VideoProfiles.BY_NAME.getValue(this.qualityMode)
            tierIdx = tierIndexFor(currentProfile.name)
        } else {
            tierIdx = if (this.networkMode == "online") 1 else 0
            currentProfile = VideoProfiles.TIERS[tierIdx]
        }
    }

    private fun tierIndexFor(name: String): Int {
        val idx = VideoProfiles.TIERS.indexOfFirst { it.name == name }
        return if (idx >= 0) idx else 1
    }

    fun setQualityMode(mode: String): VideoProfile {
        qualityMode = if (mode in VideoProfiles.VALID_MODES) mode else "auto"
        goodWindows = 0
        if (qualityMode == "auto") {
            tierIdx = if (networkMode == "online") 1 else 0
            currentProfile = VideoProfiles.TIERS[tierIdx]
        } else {
            currentProfile = VideoProfiles.BY_NAME[qualityMode] ?: VideoProfiles.P480_20
            if (currentProfile.videoEnabled) {
                tierIdx = tierIndexFor(currentProfile.name)
            }
        }
        return currentProfile
    }

    fun updateMetrics(rttMs: Double, lossPct: Double, queueDrops: Int = 0): VideoProfile {
        if (qualityMode != "auto") return currentProfile

        val targetDown: Int? = when {
            rttMs > 350.0 || lossPct > 15.0 || queueDrops >= 6 -> 3
            rttMs > 150.0 || lossPct > 6.0 || queueDrops >= 3 -> 2
            rttMs > 75.0 || lossPct > 2.5 || queueDrops >= 1 -> 1
            else -> null
        }

        if (targetDown != null && targetDown > tierIdx) {
            tierIdx = targetDown
            goodWindows = 0
            currentProfile = VideoProfiles.TIERS[tierIdx]
            return currentProfile
        }

        val healthy = (if (rttMs > 0.0) rttMs <= 65.0 else true) && lossPct <= 1.5 && queueDrops == 0
        if (targetDown == null && healthy && tierIdx > 0) {
            goodWindows += 1
            if (goodWindows >= 3) {
                goodWindows = 0
                tierIdx -= 1
                currentProfile = VideoProfiles.TIERS[tierIdx]
            }
        } else if (!healthy) {
            goodWindows = 0
        }
        return currentProfile
    }
}
