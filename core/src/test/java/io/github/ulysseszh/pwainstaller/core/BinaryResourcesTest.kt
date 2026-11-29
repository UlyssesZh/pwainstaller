package io.github.ulysseszh.pwainstaller.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BinaryResourcesTest {
	@Test fun readsShortenedPathsAndRecolorsEverySupportedEntryEncoding() {
		for (utf8 in listOf(false, true)) {
			for (offsets in 0..2) {
				for (compact in listOf(false, true)) {
					val path = "res/" + "图😀".repeat(70) + ".png"
					val table = table(offsets, compact, utf8, path)
					val original = table.copyOf()
					val expected = listOf(BinaryResources.FileResource("mipmap", "web_icon", 320, 4, path))
					assertEquals(expected, BinaryResources.files(table))
					val colored = BinaryResources.colors(table, mapOf(BinaryResources.BACKGROUND to 0x12345678))
					assertEquals(expected, BinaryResources.files(colored))
					assertEquals(table.size, colored.size)
					assertEquals(4, table.indices.count { table[it] != colored[it] })
					assertArrayEquals(original, table)
				}
			}
		}
	}

	@Test fun rejectsTruncatedTablesAndInvalidStringOffsets() {
		assertThrows(IllegalArgumentException::class.java) { BinaryResources.files(byteArrayOf()) }
		val table = table(0, false, true, "res/a.png")
		assertThrows(IllegalArgumentException::class.java) { BinaryResources.files(table.copyOf(table.size - 1)) }
		ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN).putInt(12 + 28, -1)
		assertThrows(IllegalArgumentException::class.java) { BinaryResources.files(table) }
	}

	@Test fun requiresEveryRequestedTemplateColorToExist() {
		val table = table(0, false, true, "res/a.png")
		assertThrows(IllegalArgumentException::class.java) {
			BinaryResources.colors(table, mapOf(BinaryResources.THEME to 0x12345678))
		}
	}

	private fun strings(
		values: List<String>,
		utf8: Boolean,
	): ByteArray {
		val bytes = ByteArrayOutputStream()
		val offsets = mutableListOf<Int>()

		fun length8(value: Int) {
			if (value >= 128) {
				bytes.write((value ushr 8) or 128)
			}
			bytes.write(value and 255)
		}

		for (value in values) {
			offsets.add(bytes.size())
			if (utf8) {
				val encoded = value.toByteArray(Charsets.UTF_8)
				length8(value.length)
				length8(encoded.size)
				bytes.write(encoded)
				bytes.write(0)
			} else {
				bytes.write(value.length and 255)
				bytes.write(value.length ushr 8)
				bytes.write(value.toByteArray(Charsets.UTF_16LE))
				bytes.write(byteArrayOf(0, 0))
			}
		}
		val start = 28 + offsets.size * 4
		val result = ByteBuffer.allocate((start + bytes.size() + 3) and -4).order(ByteOrder.LITTLE_ENDIAN)
		result
			.putShort(1)
			.putShort(28)
			.putInt(result.capacity())
			.putInt(values.size)
			.putInt(0)
		result
			.putInt(
				if (utf8) {
					256
				} else {
					0
				},
			).putInt(start)
			.putInt(0)
		offsets.forEach(result::putInt)
		result.put(bytes.toByteArray())
		return result.array()
	}

	private fun table(
		offsets: Int,
		compact: Boolean,
		utf8: Boolean,
		path: String,
	): ByteArray {
		val entrySize =
			if (compact) {
				8
			} else {
				16
			}
		val count =
			if (offsets == 1) {
				2
			} else {
				3
			}
		val stride =
			if (offsets == 2) {
				2
			} else {
				4
			}
		val start = (48 + count * stride + 3) and -4
		val type = ByteBuffer.allocate(start + 2 * entrySize).order(ByteOrder.LITTLE_ENDIAN)
		type
			.putShort(0x0201)
			.putShort(48)
			.putInt(type.capacity())
			.put(1)
			.put(offsets.toByte())
			.putShort(0)
		type.putInt(count).putInt(start).putInt(28)
		type.putShort(34, 320).putShort(44, 4)
		type.position(48)
		when (offsets) {
			1 -> {
				type
					.putShort(5)
					.putShort(0)
					.putShort(9)
					.putShort((entrySize / 4).toShort())
			}

			2 -> {
				type.putShort(0).putShort(-1).putShort((entrySize / 4).toShort())
			}

			else -> {
				type.putInt(0).putInt(-1).putInt(entrySize)
			}
		}
		type.position(start)
		listOf(3 to 0, 28 to BinaryResources.BACKGROUND).forEachIndexed { key, (kind, value) ->
			if (compact) {
				type.putShort(key.toShort()).putShort(((kind shl 8) or 8).toShort()).putInt(value)
			} else {
				type.putShort(8).putShort(0).putInt(key)
				type
					.putShort(8)
					.put(0)
					.put(kind.toByte())
					.putInt(value)
			}
		}
		val global = strings(listOf(path), utf8)
		val types = strings(listOf("mipmap"), utf8)
		val keys = strings(listOf("web_icon", "marker"), utf8)
		val pkg = ByteBuffer.allocate(288 + types.size + keys.size + type.capacity()).order(ByteOrder.LITTLE_ENDIAN)
		pkg
			.putShort(0x0200)
			.putShort(288)
			.putInt(pkg.capacity())
			.putInt(127)
		pkg.putInt(268, 288).putInt(276, 288 + types.size)
		pkg.position(288)
		pkg.put(types).put(keys).put(type.array())
		val table = ByteBuffer.allocate(12 + global.size + pkg.capacity()).order(ByteOrder.LITTLE_ENDIAN)
		table
			.putShort(2)
			.putShort(12)
			.putInt(table.capacity())
			.putInt(1)
			.put(global)
			.put(pkg.array())
		return table.array()
	}
}
