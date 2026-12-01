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

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * The memory access the codec needs, on heap byte arrays only.
 *
 * <p>Replaces aircompressor's {@code sun.misc.Unsafe} with the same call shape,
 * {@code (Object base, long address)}, so the codec bodies are unchanged apart
 * from the receiver. A base is always a {@code byte[]} and an address is an
 * index into it: {@link #ARRAY_BYTE_BASE_OFFSET} is 0. Multi-byte values are
 * little endian, as the zstd format defines them, on any platform.
 */
final class Memory
{
    static final Memory MEMORY = new Memory();

    static final int ARRAY_BYTE_BASE_OFFSET = 0;

    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private Memory() {}

    byte getByte(Object base, long address)
    {
        return ((byte[]) base)[(int) address];
    }

    void putByte(Object base, long address, byte value)
    {
        ((byte[]) base)[(int) address] = value;
    }

    short getShort(Object base, long address)
    {
        return (short) SHORT.get((byte[]) base, (int) address);
    }

    void putShort(Object base, long address, short value)
    {
        SHORT.set((byte[]) base, (int) address, value);
    }

    int getInt(Object base, long address)
    {
        return (int) INT.get((byte[]) base, (int) address);
    }

    void putInt(Object base, long address, int value)
    {
        INT.set((byte[]) base, (int) address, value);
    }

    long getLong(Object base, long address)
    {
        return (long) LONG.get((byte[]) base, (int) address);
    }

    void putLong(Object base, long address, long value)
    {
        LONG.set((byte[]) base, (int) address, value);
    }

    /** The bit-stream refill's read: a typed base and an int index, no conversions. */
    static long getLong(byte[] base, long address)
    {
        return (long) LONG.get(base, (int) address);
    }

    void copyMemory(Object srcBase, long srcAddress, Object destBase, long destAddress, long bytes)
    {
        System.arraycopy((byte[]) srcBase, (int) srcAddress, (byte[]) destBase, (int) destAddress, (int) bytes);
    }
}
