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

@QuiltLoaderInternal(QuiltLoaderInternalType.NEW_INTERNAL)
public class ByteArrayUtil {

	public static void appendRawBytes(byte[] array, int offset, int length, StringBuilder sb) {
		for (int index = offset; index < offset + length; index++) {
			byte b = array[index];
			int i = Byte.toUnsignedInt(b);
			if (i <= 0xF) {
				sb.append("0");
			}
			sb.append(Integer.toHexString(i));
		}
	}

	public static void appendPrefixedBytes(byte[] array, int offset, int length, StringBuilder sb, String byteSeparator,
		int maxLineLength, String lineSeparator) {

		int lineLength = 0;

		for (int index = offset; index < offset + length; index++) {
			if (lineLength > 0) {
				sb.append(byteSeparator);
			}
			byte b = array[index];
			int i = Byte.toUnsignedInt(b);
			if (i <= 0xF) {
				sb.append("0");
			}
			sb.append(Integer.toHexString(i));
			lineLength++;
			if (lineLength >= maxLineLength) {
				sb.append(lineSeparator);
				lineLength = 0;
			}
		}
	}
}
