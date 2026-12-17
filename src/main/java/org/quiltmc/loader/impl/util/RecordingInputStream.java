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

package org.quiltmc.loader.impl.util;

import java.io.IOException;
import java.io.InputStream;

/** Records bytes as they are read from a wrapped {@link InputStream}, up to a limit. (Additional read bytes are not
 * recorded, but they are returned - unlike {@link LimitedInputStream}). */
@QuiltLoaderInternal(QuiltLoaderInternalType.NEW_INTERNAL)
public class RecordingInputStream extends InputStream {

	private final InputStream source;
	public final int maxLength;
	public final ExposedByteArrayOutputStream record;

	public RecordingInputStream(InputStream src) {
		this(src, Integer.MAX_VALUE);
	}

	public RecordingInputStream(InputStream src, int maxLength) {
		this.source = src;
		this.maxLength = maxLength;
		this.record = new ExposedByteArrayOutputStream();
	}

	@Override
	public int available() throws IOException {
		return source.available();
	}

	@Override
	public int read() throws IOException {
		byte[] array = new byte[1];
		if (read(array) > 0) {
			return Byte.toUnsignedInt(array[0]);
		} else {
			return -1;
		}
	}

	@Override
	public int read(byte[] b, int off, int len) throws IOException {
		if (len <= 0) {
			return 0;
		}
		int read = source.read(b, off, len);
		if (read > 0) {
			int remaining = maxLength - record.size();
			int actualMax = Math.min(Math.min(len, read), remaining);
			if (actualMax > 0) {
				record.write(b, off, actualMax);
			}
		}
		return read;
	}

	@Override
	public void close() throws IOException {
		source.close();
	}
}
