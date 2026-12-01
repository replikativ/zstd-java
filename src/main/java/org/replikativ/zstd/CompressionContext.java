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
import static org.replikativ.zstd.Util.checkArgument;
import static org.replikativ.zstd.Util.clamp;

class CompressionContext
{
    public final CompressionParameters parameters;
    public RepeatedOffsets offsets = new RepeatedOffsets();
    public final BlockCompressionState blockCompressionState;
    public final SequenceStore sequenceStore;

    public SequenceEncodingContext sequenceEncodingContext = new SequenceEncodingContext();

    public HuffmanCompressionContext huffmanContext = new HuffmanCompressionContext();

    public CompressionContext(CompressionParameters parameters, long baseAddress, int inputSize)
    {
        this.parameters = parameters;

        int windowSize = clamp(inputSize, 1, parameters.getWindowSize());
        int blockSize = Math.min(MAX_BLOCK_SIZE, windowSize);
        int divider = (parameters.getSearchLength() == 3) ? 3 : 4;

        int maxSequences = blockSize / divider;

        sequenceStore = new SequenceStore(blockSize, maxSequences);

        blockCompressionState = new BlockCompressionState(parameters, baseAddress);
    }

    /**
     * Prepares a pooled context for a new frame at {@code baseAddress}. The
     * hash and chain tables are zeroed and the sequence store emptied (its
     * arrays are read only up to its counts); the small state that carries
     * between blocks of a frame (repeated offsets, previous Huffman and FSE
     * tables) is created anew, as in a fresh context.
     */
    public void reset(long baseAddress)
    {
        offsets = new RepeatedOffsets();
        sequenceEncodingContext = new SequenceEncodingContext();
        huffmanContext = new HuffmanCompressionContext();
        blockCompressionState.reset(baseAddress);
        sequenceStore.reset();
    }

    public void slideWindow(int slideWindowSize)
    {
        checkArgument(slideWindowSize > 0, "slideWindowSize must be positive");
        blockCompressionState.slideWindow(slideWindowSize);
    }

    public void commit()
    {
        offsets.commit();
        huffmanContext.saveChanges();
    }
}
