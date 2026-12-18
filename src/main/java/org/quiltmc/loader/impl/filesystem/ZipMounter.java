/*
 * Copyright 2025 QuiltMC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.quiltmc.loader.impl.filesystem;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Manifest;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.quiltmc.loader.api.filesystem.IOFunction;
import org.quiltmc.loader.api.filesystem.StandardZipDecompressor;
import org.quiltmc.loader.impl.filesystem.QuiltUnifiedEntry.QuiltUnifiedFolder;
import org.quiltmc.loader.impl.filesystem.QuiltUnifiedEntry.QuiltUnifiedFolderWriteable;
import org.quiltmc.loader.impl.filesystem.QuiltUnifiedEntry.QuiltUnifiedMountedFile;
import org.quiltmc.loader.impl.filesystem.QuiltZipCustomCompressedWriter.FileVersion;
import org.quiltmc.loader.impl.filesystem.QuiltZipFileSystem.CountingInputStream;
import org.quiltmc.loader.impl.filesystem.QuiltZipFileSystem.CustomZipInputStream;
import org.quiltmc.loader.impl.filesystem.ZipSource.ZipSourceResult;
import org.quiltmc.loader.impl.util.ExposedByteArrayOutputStream;
import org.quiltmc.loader.impl.util.FileUtil;
import org.quiltmc.loader.impl.util.HashUtil;
import org.quiltmc.loader.impl.util.JavaVersionUtil;
import org.quiltmc.loader.impl.util.QuiltLoaderInternal;
import org.quiltmc.loader.impl.util.QuiltLoaderInternalType;
import org.quiltmc.loader.impl.util.RecordingInputStream;

@QuiltLoaderInternal(QuiltLoaderInternalType.NEW_INTERNAL)
class ZipMounter<@NotNull FS extends QuiltMapFileSystem<FS, P>, @NotNull P extends QuiltMapPath<FS, P>> {

	private final FS fs;
	private final P dst;
	private final ZipSource source;
	private final ZipMountType mountType;
	private final long zipInZipOffset;
	private final int zipInZipLength;

	@Nullable
	final CustomZipRawStats rawStats;

	private ZipMounter(Path src, P dst, ZipMountType mountType, CustomZipRawStats rawStats) throws IOException {
		this.fs = dst.fs;
		this.dst = dst;
		this.mountType = mountType;
		this.rawStats = rawStats;
		if (rawStats != null) {
			rawStats.totalFileSize = Files.size(src);
		}

		ZipSourceResult result = ZipSource.create(src, dst.fs);
		source = result.source;
		zipInZipOffset = result.zipInZipOffset;
		zipInZipLength = result.zipInZipLength;
	}

	static <@NotNull FS extends QuiltMapFileSystem<FS, P>, @NotNull P extends QuiltMapPath<FS, P>> void mountZipAt(
		Path zip, P dst, String zipPathPrefix, ZipHandling type) throws IOException {
		mountZipAt(zip, Collections.emptyMap(), dst, zipPathPrefix, type);
	}

	/** @param referencedFiles A complete map of external files which may be referenced instead of reading the zip. (The
	 *            zip must have been written with
	 *            {@link QuiltZipFileSystem#writeQuiltCompressedFileSystem(Path, Map, Path, QuiltZipCompressionStatistics)})
	 * @throws MissingFileReferenceException if the given zip references a file which isn't present in the reference
	 *             map. */
	static <@NotNull FS extends QuiltMapFileSystem<FS, P>, @NotNull P extends QuiltMapPath<FS, P>> void mountZipAt(
		Path zip, Map<String, Path> referencedFiles, P dst, String zipPathPrefix, ZipHandling type) throws IOException {
		mountZipAt(zip, referencedFiles, dst, zipPathPrefix, type, null);
	}

	/** @param referencedFiles A complete map of external files which may be referenced instead of reading the zip. (The
	 *            zip must have been written with
	 *            {@link QuiltZipFileSystem#writeQuiltCompressedFileSystem(Path, Map, Path, QuiltZipCompressionStatistics)})
	 * @throws MissingFileReferenceException if the given zip references a file which isn't present in the reference
	 *             map. */
	static <@NotNull FS extends QuiltMapFileSystem<FS, P>, @NotNull P extends QuiltMapPath<FS, P>> void mountZipAt(
		Path zip, Map<String, Path> referencedFiles, P dst, String zipPathPrefix, ZipHandling type,
		CustomZipRawStats rawStats) throws IOException {

		ZipMountType mountType = dst.fs.isReadOnly() ? ZipMountType.READ_ONLY : ZipMountType.COPY_ON_WRITE;

		new ZipMounter<>(zip, dst, mountType, rawStats).mount(referencedFiles, zipPathPrefix, type);
	}

	private InputStream openZip() throws IOException {
		if (zipInZipOffset == 0) {
			return source.openConstructingStream();
		} else {
			return source.stream(zipInZipOffset, zipInZipLength);
		}
	}

	private void mount(Map<String, Path> referencedFiles, String zipPathPrefix, ZipHandling type) throws IOException {
		dst.fs.addSource(source);

		// Check for our header
		byte[] header = new byte[QuiltZipCustomCompressedWriter.FileVersion.HEADER_LENGTH];
		try (InputStream fileStream = openZip()) {
			InputStream from = fileStream;
			if (rawStats != null) {
				BufferedInputStream pushback = new BufferedInputStream(fileStream);
				pushback.mark(CustomZipRawStats.HEADER_SAMPLE_LENGTH);
				byte[] headerSample = FileUtil.readNBytes(pushback, CustomZipRawStats.HEADER_SAMPLE_LENGTH);
				pushback.reset();
				from = pushback;
				ExposedByteArrayOutputStream baos = new ExposedByteArrayOutputStream();
				baos.write(headerSample);
				rawStats.headerSample = baos;
			}
			BufferedInputStream pushback = new BufferedInputStream(from);
			pushback.mark(header.length);
			int readLength = pushback.read(header);
			if (readLength == 0 || readLength == -1) {
				throw new ZeroByteFileException("Zip start header not found - 0 byte file!");
			}

			if (readLength == header.length && FileVersion.PARTIAL.matches(header)) {
				if (rawStats != null) {
					rawStats.version = FileVersion.PARTIAL;
				}
				throw new PartiallyWrittenIOException();
			} else if (readLength == header.length && FileVersion.V2.matches(header)) {
				if (rawStats != null) {
					rawStats.version = FileVersion.V2;
				}
				if (!(source instanceof ZipSource.SharedByteChannels)) {
					throw new IOException(
						"Cannot read a custom compressed stream that isn't on the default file system!"
					);
				}
				int directoryStart = new DataInputStream(pushback).readInt();
				try (GZIPInputStream src = openDirectory(directoryStart)) {
					readDirectory(null, dst, new DataInputStream(src), zipPathPrefix, FileVersion.V2);
				}
			} else if (readLength == header.length && FileVersion.V3.matches(header)) {
				if (rawStats != null) {
					rawStats.version = FileVersion.V3;
				}
				if (!(source instanceof ZipSource.SharedByteChannels)) {
					throw new IOException(
						"Cannot read a custom compressed stream that isn't on the default file system!"
					);
				}
				int directoryStart = new DataInputStream(pushback).readInt();
				try (GZIPInputStream src = openDirectory(directoryStart)) {
					readDirectory(null, dst, new DataInputStream(src), zipPathPrefix, FileVersion.V3);
				}
			} else if (readLength == header.length && FileVersion.V3_REF.matches(header)) {
				if (rawStats != null) {
					rawStats.version = FileVersion.V3_REF;
				}
				if (!(source instanceof ZipSource.SharedByteChannels)) {
					throw new IOException(
						"Cannot read a custom compressed stream that isn't on the default file system!"
					);
				}
				int directoryStart = new DataInputStream(pushback).readInt();
				try (GZIPInputStream src = openDirectory(directoryStart)) {
					DataInputStream dataStream = new DataInputStream(src);

					List<ZipSource> refFileSources = new ArrayList<>();
					int refFileCount = dataStream.readUnsignedShort();

					Set<String> missingFiles = null;

					for (int index = 0; index < refFileCount; index++) {
						int strByteLength = dataStream.readUnsignedShort();
						byte[] strBytes = new byte[strByteLength];
						dataStream.readFully(strBytes);
						String name = new String(strBytes, StandardCharsets.UTF_8);
						Path refFile = referencedFiles.get(name);
						if (refFile == null) {
							if (missingFiles == null) {
								missingFiles = new HashSet<>();
							}
							missingFiles.add(name);
							continue;
						}
						final ZipSource refSrc;
						if (refFile.getFileSystem() == FileSystems.getDefault()) {
							refSrc = ZipSource.SharedByteChannels.get(refFile, dst.fs);
						} else {
							throw new IOException("Cannot reference a file that isn't on the default file system!");
						}
						refFileSources.add(refSrc);
					}

					if (missingFiles != null) {
						throw new MissingFileReferenceException(missingFiles, referencedFiles.keySet());
					}

					readDirectory(refFileSources, dst, dataStream, zipPathPrefix, FileVersion.V3_REF);
				}
			} else if (readLength <= 3) {
				throw new IOException("File is too small to contain a ZIP header! (" + readLength + " bytes)");
			} else if (header[0] != 0x50 || header[1] != 0x4b || header[2] != 0x03 || header[3] != 0x04) {
				String actuallyRead = HashUtil.hashToString(header, 0, readLength);
				throw new IOException("File header doesn't match the ZIP magic number! " + actuallyRead);
			} else {
				pushback.reset();
				initializeFromZip(pushback, zipPathPrefix);
			}
		}

		source.build();

		if (type == ZipHandling.JAR) {
			setupMultiReleaseJar();
		}
	}

	private GZIPInputStream openDirectory(int directoryStart) throws IOException {
		if (rawStats != null) {
			rawStats.directoryOffset = directoryStart;
		}
		try {
			final InputStream srcStream = source.stream(directoryStart, -1);
			final InputStream wrapped;
			if (rawStats == null) {
				wrapped = srcStream;
			} else {
				RecordingInputStream record = new RecordingInputStream(srcStream, CustomZipRawStats.DIRECTORY_SAMPLE_LENGTH);
				rawStats.directorySample = record.record;
				wrapped = record;
			}
			return new GZIPInputStream(wrapped);
		} catch (EOFException eof) {
			EOFException outer = new EOFException("Failed to open GZIP directory stream from " + directoryStart);
			outer.initCause(eof);
			throw outer;
		}
	}

	private void setupMultiReleaseJar() throws IOException {

		int javaVersion = JavaVersionUtil.getJavaVersion();
		if (javaVersion < 9) {
			return;
		}

		P metaInf = dst.resolve("META-INF");
		if (!fs.exists(metaInf)) {
			return;
		}
		P versionsPath = metaInf.resolve("versions");
		if (!fs.exists(versionsPath)) {
			return;
		}
		P manifestPath = metaInf.resolve("MANIFEST.MF");
		if (!fs.exists(manifestPath)) {
			return;
		}

		try (InputStream manifestStream = Files.newInputStream(manifestPath)) {
			Manifest manifest = new Manifest(manifestStream);
			String multiReleaseValue = manifest.getMainAttributes().getValue("Multi-Release");
			if (!"true".equalsIgnoreCase(multiReleaseValue)) {
				return;
			}
		}

		for (int version = 9; version <= javaVersion; version++) {
			P exactVersionPath = versionsPath.resolve(Integer.toString(version));
			if (!fs.exists(exactVersionPath)) {
				continue;
			}

			if (!fs.isDirectory(exactVersionPath)) {
				continue;
			}

			linkMultiReleaseEntry(exactVersionPath, dst);
		}
	}

	private void linkMultiReleaseEntry(Path from, P to) throws IOException {
		QuiltUnifiedEntry entry = fs.getEntry(from);
		if (entry instanceof QuiltUnifiedFolder) {
			QuiltUnifiedFolder folder = (QuiltUnifiedFolder) entry;
			String folderName = folder.path.name;
			if ("META-INF".equals(folderName)) {
				return;
			}

			if (!fs.isDirectory(to)) {
				fs.addEntryRequiringParent(new QuiltUnifiedFolderWriteable(to));
			}

			for (Path child : folder.getChildren()) {
				linkMultiReleaseEntry(child, to.resolve(child.getFileName()));
			}
		} else {
			fs.removeEntry(to, false);
			fs.addEntryRequiringParent(new QuiltUnifiedMountedFile(to, from, true));
		}
	}

	private void initializeFromZip(InputStream fileStream, String zipPathPrefix) throws IOException {
		try (CountingInputStream counter = new CountingInputStream(fileStream, zipInZipOffset); //
			CustomZipInputStream zip = new CustomZipInputStream(counter)//
		) {
			ZipEntry entry;
			while ((entry = zip.getNextEntry()) != null) {
				String entryName = entry.getName();

				if (!entryName.startsWith(zipPathPrefix)) {
					continue;
				}
				entryName = entryName.substring(zipPathPrefix.length());
				if (!entryName.startsWith("/")) {
					entryName = "/" + entryName;
				}

				P path = fs.getPath(entryName);

				if (entryName.endsWith("/")) {
					fs.createDirectories(path);
				} else if (fs.exists(path)) {
					throw new IOException("Duplicate entry " + path);
				} else {
					fs.addEntryAndParents(mountType.create(path, source, entry, zip));
				}
			}
		}
	}

	private void readDirectory(List<ZipSource> refFileSources, P path, DataInputStream stream, String zipPathPrefix,
		FileVersion version) throws IOException {

		String pathString = path.toString();
		if (pathString.startsWith(zipPathPrefix) || zipPathPrefix.startsWith(pathString)) {
			fs.createDirectories(path);
		}
		int childFiles = stream.readUnsignedShort();
		for (int i = 0; i < childFiles; i++) {
			int length = stream.readUnsignedByte();
			byte[] nameBytes = new byte[length];
			stream.readFully(nameBytes);
			P filePath = path.resolve(new String(nameBytes, StandardCharsets.UTF_8));

			final int refIndex;
			if (refFileSources != null) {
				refIndex = stream.readUnsignedShort();
			} else {
				refIndex = QuiltZipCustomCompressedWriter.NOT_REFERENCED_INDEX;
			}

			long offset = zipInZipOffset + stream.readInt();
			int rawSize = stream.readInt();
			int storedSize = stream.readInt();
			if (filePath.toString().startsWith(zipPathPrefix)) {
				ZipSource actualSource = source;
				if (refFileSources != null && refIndex != QuiltZipCustomCompressedWriter.NOT_REFERENCED_INDEX) {
					if (refIndex >= refFileSources.size()) {
						throw new IOException(
							"Invalid referenced file index - there's only " + refFileSources.size()
								+ ", but asked for [" + refIndex + "]"
						);
					}
					actualSource = refFileSources.get(refIndex);
				}

				if (rawSize < 0) {
					throw new IOException("Raw Size cannot be negative! (was " + rawSize + ")");
				}

				final IOFunction<InputStream, InputStream> decompressor;

				check_sizes: {
					if (storedSize < 0) {
						if (storedSize == -1) {
							if (version != FileVersion.V2) {
								decompressor = null;
								storedSize = rawSize;
								break check_sizes;
							}
						}
						throw new IOException("Stored size cannot be negative (was " + rawSize + ")");
					}

					decompressor = StandardZipDecompressor.INSTANCE;
				}

				fs.addEntryAndParents(
					mountType.create(filePath, actualSource, offset, storedSize, rawSize, decompressor)
				);
			}
		}

		int childFolders = stream.readUnsignedShort();
		for (int i = 0; i < childFolders; i++) {
			int length = stream.readUnsignedByte();
			byte[] nameBytes = new byte[length];
			stream.readFully(nameBytes);
			String name = new String(nameBytes, StandardCharsets.UTF_8);
			readDirectory(refFileSources, path.resolve(name), stream, zipPathPrefix, version);
		}
	}
}
