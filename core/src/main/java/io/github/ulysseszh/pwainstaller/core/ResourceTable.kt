package io.github.ulysseszh.pwainstaller.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads scalar entries without assuming that aapt preserves resource ZIP paths. */
internal class ResourceTable(
	private val bytes: ByteArray,
) {
	private data class Chunk(
		val offset: Int,
		val type: Int,
		val header: Int,
		val size: Int,
	) {
		val end get() = offset + size
	}

	data class Value(
		val type: String,
		val name: String,
		val density: Int,
		val sdk: Int,
		val dataType: Int,
		val offset: Int,
	)

	val data: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
	private val children: List<Chunk>
	val strings: List<String>

	init {
		val root = chunk(0, bytes.size)
		require(root.type == 2 && root.header >= 12 && root.size == bytes.size) { "Invalid resource table" }
		children = chunks(root.header, root.end).toList()
		strings = stringPool(requireNotNull(children.firstOrNull { it.type == 1 }) { "Missing resource strings" }.offset, root.end)
	}

	private fun short(offset: Int) = data.getShort(offset).toInt() and 65535

	private fun chunk(
		offset: Int,
		limit: Int,
	): Chunk {
		require(offset >= 0 && offset <= limit - 8) { "Invalid resource chunk" }
		val header = short(offset + 2)
		val size = data.getInt(offset + 4)
		require(header >= 8 && size >= header && size <= limit - offset) { "Invalid resource chunk size" }
		return Chunk(offset, short(offset), header, size)
	}

	private fun chunks(
		start: Int,
		end: Int,
	): Sequence<Chunk> =
		sequence {
			var offset = start
			while (offset < end) {
				val next = chunk(offset, end)
				yield(next)
				offset = next.end
			}
		}

	private fun length8(input: ByteBuffer): Int {
		val first = input.get().toInt() and 255
		return if (first and 128 == 0) {
			first
		} else {
			((first and 127) shl 8) or (input.get().toInt() and 255)
		}
	}

	private fun length16(input: ByteBuffer): Int {
		val first = input.short.toInt() and 65535
		return if (first and 32768 == 0) {
			first
		} else {
			((first and 32767) shl 16) or (input.short.toInt() and 65535)
		}
	}

	private fun stringPool(
		offset: Int,
		limit: Int,
	): List<String> {
		val pool = chunk(offset, limit)
		require(pool.type == 1 && pool.header >= 28) { "Invalid resource string pool" }
		val count = data.getInt(offset + 8)
		val start = data.getInt(offset + 20)
		val styles = data.getInt(offset + 24)
		require(count >= 0 && start in pool.header..pool.size && count <= (start - pool.header) / 4) { "Invalid resource strings" }
		require(styles == 0 || styles in start..pool.size) { "Invalid resource styles" }
		val end =
			if (styles == 0) {
				pool.end
			} else {
				offset + styles
			}
		val utf8 = data.getInt(offset + 16) and 256 != 0
		return List(count) { index ->
			val relative = data.getInt(offset + pool.header + index * 4)
			require(relative >= 0 && relative < end - offset - start) { "Invalid resource string offset" }
			val input =
				data.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply {
					position(offset + start + relative)
					limit(end)
				}
			if (utf8) {
				length8(input)
				val length = length8(input)
				require(length < input.remaining()) { "Invalid UTF-8 resource string" }
				ByteArray(length).also(input::get).toString(Charsets.UTF_8).also {
					require(input.get().toInt() == 0) { "Invalid resource string terminator" }
				}
			} else {
				val length = length16(input)
				require(length <= (input.remaining() - 2) / 2) { "Invalid UTF-16 resource string" }
				ByteArray(length * 2).also(input::get).toString(Charsets.UTF_16LE).also {
					require(input.short.toInt() == 0) { "Invalid resource string terminator" }
				}
			}
		}
	}

	fun forEach(action: (Value) -> Unit) {
		for (pkg in children.filter { it.type == 0x0200 }) {
			require(pkg.header >= 284) { "Invalid resource package" }
			val typeOffset = data.getInt(pkg.offset + 268)
			val keyOffset = data.getInt(pkg.offset + 276)
			require(typeOffset in pkg.header until pkg.size && keyOffset in pkg.header until pkg.size) { "Invalid package string pools" }
			val types = stringPool(pkg.offset + typeOffset, pkg.end)
			val keys = stringPool(pkg.offset + keyOffset, pkg.end)
			for (type in chunks(pkg.offset + pkg.header, pkg.end).filter { it.type == 0x0201 }) {
				values(type, types, keys, action)
			}
		}
	}

	private fun values(
		type: Chunk,
		types: List<String>,
		keys: List<String>,
		action: (Value) -> Unit,
	) {
		require(type.header >= 48 && data.getInt(type.offset + 20) in 28..type.header - 20) { "Invalid resource configuration" }
		val id = (bytes[type.offset + 8].toInt() and 255) - 1
		require(id in types.indices) { "Invalid resource type ID" }
		val flags = bytes[type.offset + 9].toInt() and 255
		val count = data.getInt(type.offset + 12)
		val entries = data.getInt(type.offset + 16)
		val stride =
			if (flags and 2 != 0) {
				2
			} else {
				4
			}
		require(count >= 0 && entries in type.header..type.size && count <= (entries - type.header) / stride) { "Invalid resource entries" }
		repeat(count) { index ->
			val address = type.offset + type.header + index * stride
			val relative =
				when {
					flags and 1 != 0 -> {
						short(address + 2) * 4
					}

					flags and 2 != 0 -> {
						val value = short(address)
						if (value == 65535) {
							-1
						} else {
							value * 4
						}
					}

					else -> {
						data.getInt(address)
					}
				}
			if (relative == -1) {
				return@repeat
			}
			require(relative >= 0 && relative <= type.size - entries - 8) { "Invalid resource entry offset" }
			val entry = type.offset + entries + relative
			val entryFlags = short(entry + 2)
			if (entryFlags and 1 != 0) {
				return@repeat
			}
			val compact = entryFlags and 8 != 0
			val key =
				if (compact) {
					short(entry)
				} else {
					data.getInt(entry + 4)
				}
			require(key in keys.indices) { "Invalid resource name" }
			val value =
				if (compact) {
					entry
				} else {
					val size = short(entry)
					require(size >= 8 && size <= type.end - entry - 8) { "Invalid resource value offset" }
					(entry + size).also { require(short(it) == 8) { "Invalid resource value" } }
				}
			val dataType =
				if (compact) {
					entryFlags ushr 8
				} else {
					bytes[value + 3].toInt() and 255
				}
			action(Value(types[id], keys[key], short(type.offset + 34), short(type.offset + 44), dataType, value + 4))
		}
	}
}
