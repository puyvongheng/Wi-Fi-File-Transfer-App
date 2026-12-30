"""Adaptive video resolution, FPS, and JPEG quality controller for LAN and WAN/Overlay VPN calls."""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class VideoProfile:
    name: str
    cam_w: int
    cam_h: int
    cam_fps: int
    cam_quality: int
    screen_w: int
    screen_h: int
    screen_fps: int
    screen_quality: int
    video_enabled: bool = True

    @property
    def short_label(self) -> str:
        if not self.video_enabled:
            return "Audio Only"
        return f"{self.cam_h}p@{self.cam_fps}"


PROFILE_720P30 = VideoProfile(
    name="720p30",
    cam_w=1280,
    cam_h=720,
    cam_fps=30,
    cam_quality=68,
    screen_w=1280,
    screen_h=720,
    screen_fps=15,
    screen_quality=62,
)
PROFILE_480P20 = VideoProfile(
    name="480p20",
    cam_w=854,
    cam_h=480,
    cam_fps=20,
    cam_quality=55,
    screen_w=960,
    screen_h=540,
    screen_fps=10,
    screen_quality=52,
)
PROFILE_360P12 = VideoProfile(
    name="360p12",
    cam_w=640,
    cam_h=360,
    cam_fps=12,
    cam_quality=42,
    screen_w=720,
    screen_h=405,
    screen_fps=6,
    screen_quality=40,
)
PROFILE_240P6 = VideoProfile(
    name="240p6",
    cam_w=320,
    cam_h=240,
    cam_fps=6,
    cam_quality=32,
    screen_w=480,
    screen_h=270,
    screen_fps=4,
    screen_quality=32,
)
PROFILE_AUDIO_ONLY = VideoProfile(
    name="audio_only",
    cam_w=0,
    cam_h=0,
    cam_fps=0,
    cam_quality=0,
    screen_w=0,
    screen_h=0,
    screen_fps=0,
    screen_quality=0,
    video_enabled=False,
)

# Ordered from highest to lowest quality
VIDEO_TIERS: tuple[VideoProfile, ...] = (
    PROFILE_720P30,
    PROFILE_480P20,
    PROFILE_360P12,
    PROFILE_240P6,
)

PROFILES_BY_NAME: dict[str, VideoProfile] = {
    "720p30": PROFILE_720P30,
    "480p20": PROFILE_480P20,
    "360p12": PROFILE_360P12,
    "240p6": PROFILE_240P6,
    "audio_only": PROFILE_AUDIO_ONLY,
}

VALID_QUALITY_MODES = ("auto", "720p30", "480p20", "360p12", "audio_only")


@dataclass(frozen=True)
class CallTelemetry:
    transport: str  # "UDP" | "TLS"
    profile_name: str
    width: int
    height: int
    fps: int
    rtt_ms: float
    loss_pct: float
    network_mode: str  # "local" | "online"
    video_enabled: bool = True

    @property
    def summary_text(self) -> str:
        res = f"{self.height}p@{self.fps}" if self.video_enabled else "Audio Only"
        parts = [self.transport, res]
        if self.rtt_ms > 0:
            parts.append(f"{self.rtt_ms:.0f}ms")
        if self.transport == "UDP":
            parts.append(f"{self.loss_pct:.1f}% loss")
        return " • ".join(parts)


class AdaptiveMediaController:
    """Dynamically adjusts video resolution, FPS, and JPEG quality based on RTT, packet loss, and queue pressure."""

    def __init__(self, network_mode: str = "local", quality_mode: str = "auto") -> None:
        self.network_mode = "online" if network_mode == "online" else "local"
        self.quality_mode = quality_mode if quality_mode in VALID_QUALITY_MODES else "auto"
        self._good_windows = 0
        if self.quality_mode != "auto" and self.quality_mode in PROFILES_BY_NAME:
            self._tier_idx = self._tier_index_for(self.quality_mode)
            self._current = PROFILES_BY_NAME[self.quality_mode]
        else:
            # Start conservatively at 480p20 on WAN/online networks and 720p30 on LAN
            self._tier_idx = 1 if self.network_mode == "online" else 0
            self._current = VIDEO_TIERS[self._tier_idx]

    @property
    def current_profile(self) -> VideoProfile:
        return self._current

    @staticmethod
    def _tier_index_for(name: str) -> int:
        for i, p in enumerate(VIDEO_TIERS):
            if p.name == name:
                return i
        return 1

    def set_quality_mode(self, mode: str) -> VideoProfile:
        self.quality_mode = mode if mode in VALID_QUALITY_MODES else "auto"
        self._good_windows = 0
        if self.quality_mode == "auto":
            self._tier_idx = 1 if self.network_mode == "online" else 0
            self._current = VIDEO_TIERS[self._tier_idx]
        else:
            self._current = PROFILES_BY_NAME.get(self.quality_mode, PROFILE_480P20)
            if self._current.video_enabled:
                self._tier_idx = self._tier_index_for(self._current.name)
        return self._current

    def update_metrics(self, rtt_ms: float, loss_pct: float, queue_drops: int = 0) -> VideoProfile:
        if self.quality_mode != "auto":
            return self._current

        target_down: int | None = None
        if rtt_ms > 350.0 or loss_pct > 15.0 or queue_drops >= 6:
            target_down = 3  # 240p6
        elif rtt_ms > 150.0 or loss_pct > 6.0 or queue_drops >= 3:
            target_down = 2  # 360p12
        elif rtt_ms > 75.0 or loss_pct > 2.5 or queue_drops >= 1:
            target_down = 1  # 480p20

        if target_down is not None and target_down > self._tier_idx:
            # Fast downgrade on congestion
            self._tier_idx = target_down
            self._good_windows = 0
            self._current = VIDEO_TIERS[self._tier_idx]
            return self._current

        # Upgrade only after 3 consecutive healthy evaluation windows (6s hysteresis)
        healthy = (rtt_ms <= 65.0 if rtt_ms > 0 else True) and loss_pct <= 1.5 and queue_drops == 0
        if target_down is None and healthy and self._tier_idx > 0:
            self._good_windows += 1
            if self._good_windows >= 3:
                self._good_windows = 0
                self._tier_idx -= 1
                self._current = VIDEO_TIERS[self._tier_idx]
        elif not healthy:
            self._good_windows = 0

        return self._current
