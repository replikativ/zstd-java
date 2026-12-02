/*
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
package org.replikativ.zstd;



import static java.lang.String.format;
import static java.util.Objects.requireNonNull;
import static org.replikativ.zstd.Memory.ARRAY_BYTE_BASE_OFFSET;

public class ZstdJavaDecompressor
        implements ZstdDecompressor
{
    private final ZstdFrameDecompressor decompressor = new ZstdFrameDecompressor();

    @Override
    public int decompress(byte[] input, int inputOffset, int inputLength, byte[] output, int outputOffset, int maxOutputLength)
            throws MalformedInputException
    {
        verifyRange(input, inputOffset, inputLength);
        verifyRange(output, outputOffset, maxOutputLength);

        long inputAddress = (long) ARRAY_BYTE_BASE_OFFSET + inputOffset;
        long inputLimit = inputAddress + inputLength;
        long outputAddress = (long) ARRAY_BYTE_BASE_OFFSET + outputOffset;
        long outputLimit = outputAddress + maxOutputLength;

        try {
            return decompressor.decompress(input, inputAddress, inputLimit, output, outputAddress, outputLimit);
        }
        catch (MalformedInputException e) {
            throw e;
        }
        catch (RuntimeException e) {
            // ranges are checked above, so anything else is corrupt input
            throw MalformedInputException.of(inputOffset, e);
        }
    }


    @Override
    public long getDecompressedSize(byte[] input, int offset, int length)
    {
        verifyRange(input, offset, length);
        long baseAddress = (long) ARRAY_BYTE_BASE_OFFSET + offset;
        try {
            return ZstdFrameDecompressor.getDecompressedSize(input, baseAddress, baseAddress + length);
        }
        catch (MalformedInputException e) {
            throw e;
        }
        catch (RuntimeException e) {
            throw MalformedInputException.of(offset, e);
        }
    }

    private static void verifyRange(byte[] data, int offset, int length)
    {
        requireNonNull(data, "data is null");
        if (offset < 0 || length < 0 || offset > data.length - length) {
            throw new IllegalArgumentException(format("Invalid offset or length (%s, %s) in array of length %s", offset, length, data.length));
        }
    }
}
