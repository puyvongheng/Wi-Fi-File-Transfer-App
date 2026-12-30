package com.koyshare.core.security

import java.io.File

/**
 * Validates wire relative paths against traversal, reserved names, and illegal characters.
 * Mirrors windows/network/security.py exactly.
 */
object PathSanitizer {
    private val RESERVED_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )
    private val DRIVE_PREFIX = Regex("^[A-Za-z]:")
    private val ILLEGAL_CHARS = charArrayOf('<', '>', ':', '"', '|', '?', '*')

    fun sanitizeRelativePath(rawPath: String): String {
        if (rawPath.isEmpty() || rawPath.contains('\u0000')) {
            throw SecurityException("Empty path or NUL byte detected")
        }
        if (rawPath.any { it.code < 0x20 }) {
            throw SecurityException("Control character in path")
        }
        if (rawPath.startsWith("/") || rawPath.startsWith("\\")) {
            throw SecurityException("Absolute path rejected")
        }
        if (DRIVE_PREFIX.containsMatchIn(rawPath)) {
            throw SecurityException("Drive-prefixed path rejected")
        }

        val normalized = rawPath.replace('\\', '/')
        if (normalized.startsWith("/") || normalized.endsWith("/")) {
            throw SecurityException("Invalid leading or trailing slash")
        }

        val parts = normalized.split('/')
        for (part in parts) {
            if (part.isEmpty() || part == "." || part == "..") {
                throw SecurityException("Traversal or empty segment in path")
            }
            if (part.endsWith(".") || part.endsWith(" ")) {
                throw SecurityException("Invalid trailing dot or space in segment")
            }
            val stem = part.substringBefore('.').uppercase()
            if (stem in RESERVED_NAMES) {
                throw SecurityException("Reserved Windows filename rejected: $part")
            }
            if (part.any { it in ILLEGAL_CHARS }) {
                throw SecurityException("Illegal filename character in segment: $part")
            }
        }
        return parts.joinToString("/")
    }

    fun resolveSafeDestination(rootDir: File, relativePath: String): File {
        val clean = sanitizeRelativePath(relativePath)
        val rootCanonical = rootDir.canonicalFile
        val target = File(rootCanonical, clean).canonicalFile
        val rootPrefix = rootCanonical.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        if (!target.path.startsWith(rootPrefix)) {
            throw SecurityException("Path escapes destination root: $relativePath")
        }
        return target
    }

    fun uniqueDestinationFile(target: File): File {
        if (!target.exists()) return target
        val parent = target.parentFile ?: File(".")
        val name = target.name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = File(parent, "$stem ($counter)$ext")
            if (!candidate.exists()) return candidate
            counter++
        }
    }

    fun formatFingerprintShort(fingerprint: String): String {
        val upper = fingerprint.uppercase()
        return upper.take(24).chunked(4).joinToString(":")
    }
}
