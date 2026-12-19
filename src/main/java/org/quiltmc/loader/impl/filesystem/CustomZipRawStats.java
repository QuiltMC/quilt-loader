/*
 * Copyright 2026 QuiltMC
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

import java.util.Arrays;

import org.quiltmc.loader.impl.filesystem.QuiltZipCustomCompressedWriter.FileVersion;
import org.quiltmc.loader.impl.util.ByteArrayUtil;
import org.quiltmc.loader.impl.util.ExposedByteArrayOutputStream;
import org.quiltmc.loader.impl.util.QuiltLoaderInternal;
import org.quiltmc.loader.impl.util.QuiltLoaderInternalType;

@QuiltLoaderInternal(QuiltLoaderInternalType.NEW_INTERNAL)
public final class CustomZipRawStats {

	static final int HEADER_SAMPLE_LENGTH = 1 << 8;
	static final int DIRECTORY_SAMPLE_LENGTH = 1 << 11;

	FileVersion version;
	int directoryOffset;
	long totalFileSize;
	ExposedByteArrayOutputStream headerSample;
	ExposedByteArrayOutputStream directorySample;

	public boolean isIdentical(CustomZipRawStats other) {
		if (other == null) {
			return false;
		}
		return version == other.version//
			&& directoryOffset == other.directoryOffset//
			&& totalFileSize == other.totalFileSize//
			&& isHeaderEqual(other) //
			&& isDirectoryEqual(other)//
		;
	}

	public boolean isHeaderEqual(CustomZipRawStats other) {
		return areEqual(headerSample, other.headerSample);
	}

	public boolean isDirectoryEqual(CustomZipRawStats other) {
		return areEqual(directorySample, other.directorySample);
	}

	private static boolean areEqual(ExposedByteArrayOutputStream baos1, ExposedByteArrayOutputStream baos2) {
		if (baos1 == null) {
			return baos2 == null;
		}
		if (baos2 == null) {
			return false;
		}
		byte[] rawArray1 = baos1.getArray();
		byte[] rawArray2 = baos2.getArray();
		rawArray1 = Arrays.copyOf(
			rawArray1, Math.min(Math.min(rawArray1.length, baos1.size()), DIRECTORY_SAMPLE_LENGTH)
		);
		rawArray2 = Arrays.copyOf(
			rawArray2, Math.min(Math.min(rawArray2.length, baos2.size()), DIRECTORY_SAMPLE_LENGTH)
		);
		return Arrays.equals(rawArray1, rawArray2);
	}

	public void appendMetadata(StringBuilder sb) {
		sb.append("\n\tVersion = " + version);
		sb.append("\n\tDirectory offset = " + directoryOffset + " ( 0x" + Integer.toHexString(directoryOffset) + " )");
		sb.append("\n\tFile size = " + totalFileSize + " ( 0x" + Long.toHexString(totalFileSize) + " )");
	}

	public void appendHeaderSample(StringBuilder sb, String linePrefix) {
		appendSample(sb, linePrefix, headerSample);
	}

	public void appendDirectorySample(StringBuilder sb, String linePrefix) {
		appendSample(sb, linePrefix, directorySample);
	}

	private static void appendSample(StringBuilder sb, String linePrefix, ExposedByteArrayOutputStream sample) {
		ExposedByteArrayOutputStream baos = sample;
		if (baos == null) {
			sb.append("null;");
			return;
		}

		byte[] array = baos.getArray();
		array = Arrays.copyOf(array, Math.min(baos.size(), DIRECTORY_SAMPLE_LENGTH));

		ByteArrayUtil.appendPrefixedBytes(array, 0, array.length, sb, " ", 32, linePrefix);
	}
}
