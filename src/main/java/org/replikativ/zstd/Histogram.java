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

import java.util.Arrays;

import static org.replikativ.zstd.Memory.ARRAY_BYTE_BASE_OFFSET;

final class Histogram
{
    private Histogram()
    {
    }

    // Four interleaved count arrays, merged at the end (zstd's HIST_count_parallel):
    // consecutive equal bytes then increment different arrays instead of waiting
    // on each other. The counts are the same as a single pass.
    private static void count(Object inputBase, long inputAddress, int inputSize, int[] counts)
    {
        byte[] input = (byte[]) inputBase;
        int i = (int) inputAddress;
        int end = i + inputSize;

        Arrays.fill(counts, 0);
        int[] counts1 = new int[256];
        int[] counts2 = new int[256];
        int[] counts3 = new int[256];

        for (; i + 4 <= end; i += 4) {
            counts[input[i] & 0xFF]++;
            counts1[input[i + 1] & 0xFF]++;
            counts2[input[i + 2] & 0xFF]++;
            counts3[input[i + 3] & 0xFF]++;
        }
        for (; i < end; i++) {
            counts[input[i] & 0xFF]++;
        }
        // callers pass arrays sized for their alphabet; a symbol beyond it never occurs
        int symbols = Math.min(256, counts.length);
        for (int symbol = 0; symbol < symbols; symbol++) {
            counts[symbol] += counts1[symbol] + counts2[symbol] + counts3[symbol];
        }
    }

    public static int findLargestCount(int[] counts, int maxSymbol)
    {
        int max = 0;
        for (int i = 0; i <= maxSymbol; i++) {
            if (counts[i] > max) {
                max = counts[i];
            }
        }

        return max;
    }

    public static int findMaxSymbol(int[] counts, int maxSymbol)
    {
        while (counts[maxSymbol] == 0) {
            maxSymbol--;
        }
        return maxSymbol;
    }

    public static void count(byte[] input, int length, int[] counts)
    {
        count(input, ARRAY_BYTE_BASE_OFFSET, length, counts);
    }
}
