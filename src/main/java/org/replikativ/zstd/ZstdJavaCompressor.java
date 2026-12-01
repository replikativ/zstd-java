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


import static org.replikativ.zstd.Constants.MAX_BLOCK_SIZE;
import static java.lang.String.format;
import static java.util.Objects.requireNonNull;
import static org.replikativ.zstd.Memory.ARRAY_BYTE_BASE_OFFSET;

public class ZstdJavaCompressor
        implements ZstdCompressor
{
    // Contexts by parameters, borrowed for one call and returned: the hash
    // tables and sequence buffers are allocated once instead of per call. A
    // borrowed context belongs to one thread, so an instance stays safe to
    // share; the pool holds at most as many contexts as ran at once.
    private static final int MAX_POOLED = Math.max(4, Runtime.getRuntime().availableProcessors());

    private final java.util.concurrent.ConcurrentHashMap<CompressionParameters, java.util.concurrent.ConcurrentLinkedQueue<CompressionContext>> contexts =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public int maxCompressedLength(int uncompressedSize)
    {
        int result = uncompressedSize + (uncompressedSize >>> 8);

        if (uncompressedSize < MAX_BLOCK_SIZE) {
            result += (MAX_BLOCK_SIZE - uncompressedSize) >>> 11;
        }

        return result;
    }

    @Override
    public int compress(byte[] input, int inputOffset, int inputLength, byte[] output, int outputOffset, int maxOutputLength)
    {
        verifyRange(input, inputOffset, inputLength);
        verifyRange(output, outputOffset, maxOutputLength);

        long inputAddress = (long) ARRAY_BYTE_BASE_OFFSET + inputOffset;
        long outputAddress = (long) ARRAY_BYTE_BASE_OFFSET + outputOffset;

        CompressionParameters parameters = CompressionParameters.compute(CompressionParameters.DEFAULT_COMPRESSION_LEVEL, inputLength);
        java.util.concurrent.ConcurrentLinkedQueue<CompressionContext> pool =
                contexts.computeIfAbsent(parameters, p -> new java.util.concurrent.ConcurrentLinkedQueue<>());
        CompressionContext context = pool.poll();
        if (context == null) {
            // sized for the parameters' whole window, so it serves any input they are computed for
            context = new CompressionContext(parameters, inputAddress, Integer.MAX_VALUE);
        }
        context.reset(inputAddress);
        try {
            return ZstdFrameCompressor.compress(input, inputAddress, inputAddress + inputLength, output, outputAddress, outputAddress + maxOutputLength, parameters, context);
        }
        finally {
            // a burst of threads must not keep its contexts for good
            if (pool.size() < MAX_POOLED) {
                pool.offer(context);
            }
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
