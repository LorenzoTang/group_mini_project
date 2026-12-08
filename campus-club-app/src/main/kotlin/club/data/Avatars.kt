package club.data

import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

internal const val MAX_AVATAR_BYTES = 8 * 1024 * 1024
private const val AVATAR_SIZE = 384
private const val MAX_IMAGE_PIXELS = 40_000_000

internal class Avatars(private val directory: Path) {
    fun exists(userId: String): Boolean = Files.isRegularFile(pathFor(userId))

    fun read(userId: String): ByteArray? = try {
        Files.readAllBytes(pathFor(userId))
    } catch (_: NoSuchFileException) {
        null
    }

    fun save(userId: String, bytes: ByteArray): Boolean {
        val image = try {
            readThumbnail(bytes) ?: return false
        } catch (_: IOException) {
            return false
        }
        Files.createDirectories(directory)
        val temporary = Files.createTempFile(directory, "avatar-", ".tmp")
        try {
            check(ImageIO.write(image, "png", temporary.toFile()))
            Files.move(temporary, pathFor(userId), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return true
    }

    private fun pathFor(userId: String): Path {
        val filename = Base64.getUrlEncoder().withoutPadding().encodeToString(userId.toByteArray(Charsets.UTF_8))
        return directory.resolve("$filename.png")
    }

    private fun readThumbnail(bytes: ByteArray): BufferedImage? {
        MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                if (reader.formatName.lowercase() !in setOf("jpeg", "png")) return null
                reader.setInput(input, true, true)
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                if (width.toLong() * height > MAX_IMAGE_PIXELS) return null
                val side = minOf(width, height)
                val sample = maxOf(1, side / AVATAR_SIZE)
                val params = reader.defaultReadParam.apply {
                    sourceRegion = Rectangle((width - side) / 2, (height - side) / 2, side, side)
                    setSourceSubsampling(sample, sample, 0, 0)
                }
                val source = reader.read(0, params)
                val avatar = BufferedImage(AVATAR_SIZE, AVATAR_SIZE, BufferedImage.TYPE_INT_ARGB)
                val graphics = avatar.createGraphics()
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    graphics.drawImage(source, 0, 0, AVATAR_SIZE, AVATAR_SIZE, null)
                } finally {
                    graphics.dispose()
                }
                return avatar
            } finally {
                reader.dispose()
            }
        }
    }
}
