package io.github.ulysseszh.pwainstaller.core

/** Reads resource identities and updates colors without changing resource IDs or offsets. */
object BinaryResources {
	const val BACKGROUND = 0xff010203.toInt()
	const val THEME = 0xff040506.toInt()
	const val DARK_BACKGROUND = 0xff070809.toInt()
	const val DARK_THEME = 0xff0a0b0c.toInt()

	data class FileResource(
		val type: String,
		val name: String,
		val density: Int,
		val sdk: Int,
		val path: String,
	)

	/** AAPT2 can shorten ZIP paths while keeping these resource identities intact. */
	fun files(table: ByteArray): List<FileResource> {
		val resources = ResourceTable(table)
		return buildList {
			resources.forEach { value ->
				if (value.dataType == 3) {
					val index = resources.data.getInt(value.offset)
					require(index in resources.strings.indices) { "Invalid resource file string" }
					val path = resources.strings[index]
					if (path.startsWith("res/")) {
						add(FileResource(value.type, value.name, value.density, value.sdk, path))
					}
				}
			}
		}
	}

	fun colors(
		table: ByteArray,
		replacements: Map<Int, Int>,
	): ByteArray {
		val result = table.copyOf()
		val resources = ResourceTable(result)
		val found = mutableSetOf<Int>()
		resources.forEach { value ->
			if (value.dataType in 28..31) {
				val original = resources.data.getInt(value.offset)
				replacements[original]?.let {
					resources.data.putInt(value.offset, it)
					found.add(original)
				}
			}
		}
		require(found.containsAll(replacements.keys)) { "Missing template colors" }
		return result
	}
}
