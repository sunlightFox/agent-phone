package top.niunaijun.blackbox.fake.service;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import java.io.FileDescriptor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import top.niunaijun.blackbox.EngineDiag;

/**
 * Transaction-level identity absorption for external service binders.
 *
 * A guest process runs under the host uid but presents the guest
 * package. Absorbing identity in the bind intent is not enough:
 * broker-style services validate the client package inside the first
 * request parcelable, which the guest client library builds from
 * Context.getPackageName() after bind. Wrapping the delivered service
 * binder lets every transaction present the identity that matches the
 * calling uid: exact guest-package strings in the request parcel are
 * rewritten to the host package, host-package strings in the reply
 * are rewritten back, and binder objects crossing in either direction
 * are wrapped recursively (guest callbacks handed to the service, and
 * service binders handed back through those callbacks) so the whole
 * conversation stays absorbed. No permissions are fabricated; the
 * service simply sees the host package that owns the calling uid,
 * exactly as if the host app itself had bound.
 */
public final class ExternalBinderIdentity {
    private ExternalBinderIdentity() {
    }

    private static final Map<IBinder, ExternalBinder> sExternal =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<IBinder, CallbackBinder> sCallbacks =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final int BUNDLE_MAGIC = 0x4C444E42; // 'BNDL'

    private enum WrapMode {NONE, WRAP_CALLBACK, WRAP_EXTERNAL}

    /** Wrap a binder delivered by an external service to the guest. */
    public static IBinder wrapExternal(IBinder real, String guestPkg, String hostPkg) {
        if (real == null || guestPkg == null || hostPkg == null
                || guestPkg.equals(hostPkg) || real instanceof ExternalBinder
                || real instanceof CallbackBinder) {
            return real;
        }
        synchronized (sExternal) {
            ExternalBinder wrapped = sExternal.get(real);
            if (wrapped == null) {
                wrapped = new ExternalBinder(real, guestPkg, hostPkg);
                sExternal.put(real, wrapped);
            }
            return wrapped;
        }
    }

    /** Wrap a guest callback binder handed to an external service. */
    static IBinder wrapCallback(IBinder guestBinder, String guestPkg, String hostPkg) {
        if (guestBinder == null || guestBinder instanceof ExternalBinder
                || guestBinder instanceof CallbackBinder) {
            return guestBinder;
        }
        synchronized (sCallbacks) {
            CallbackBinder wrapped = sCallbacks.get(guestBinder);
            if (wrapped == null) {
                wrapped = new CallbackBinder(guestBinder, guestPkg, hostPkg);
                sCallbacks.put(guestBinder, wrapped);
            }
            return wrapped;
        }
    }

    private static final class ExternalBinder implements IBinder {
        private final IBinder mReal;
        private final String mGuestPkg;
        private final String mHostPkg;

        ExternalBinder(IBinder real, String guestPkg, String hostPkg) {
            mReal = real;
            mGuestPkg = guestPkg;
            mHostPkg = hostPkg;
        }

        @Override
        public boolean transact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            Parcel rewritten = rewrite(data, mGuestPkg, mHostPkg,
                    WrapMode.WRAP_CALLBACK, "external_request", code);
            try {
                boolean ok = mReal.transact(code,
                        rewritten != null ? rewritten : data, reply, flags);
                if (reply != null) {
                    rewriteInPlace(reply, mHostPkg, mGuestPkg,
                            WrapMode.WRAP_EXTERNAL, "external_reply", code);
                }
                return ok;
            } finally {
                if (rewritten != null) rewritten.recycle();
            }
        }

        @Override
        public String getInterfaceDescriptor() throws RemoteException {
            return mReal.getInterfaceDescriptor();
        }

        @Override
        public boolean pingBinder() {
            return mReal.pingBinder();
        }

        @Override
        public boolean isBinderAlive() {
            return mReal.isBinderAlive();
        }

        @Override
        public IInterface queryLocalInterface(String descriptor) {
            // Force the proxy path so transact() above is always taken;
            // the real external binder is remote and answers null here
            // anyway.
            return null;
        }

        @Override
        public void dump(FileDescriptor fd, String[] args) throws RemoteException {
            mReal.dump(fd, args);
        }

        @Override
        public void dumpAsync(FileDescriptor fd, String[] args) throws RemoteException {
            mReal.dumpAsync(fd, args);
        }

        @Override
        public void linkToDeath(DeathRecipient recipient, int flags)
                throws RemoteException {
            mReal.linkToDeath(recipient, flags);
        }

        @Override
        public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            return mReal.unlinkToDeath(recipient, flags);
        }
    }

    private static final class CallbackBinder extends Binder {
        private final IBinder mGuestBinder;
        private final String mGuestPkg;
        private final String mHostPkg;

        CallbackBinder(IBinder guestBinder, String guestPkg, String hostPkg) {
            mGuestBinder = guestBinder;
            mGuestPkg = guestPkg;
            mHostPkg = hostPkg;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            Parcel rewritten = rewrite(data, mHostPkg, mGuestPkg,
                    WrapMode.WRAP_EXTERNAL, "callback_request", code);
            try {
                boolean ok = mGuestBinder.transact(code,
                        rewritten != null ? rewritten : data, reply, flags);
                if (reply != null) {
                    rewriteInPlace(reply, mGuestPkg, mHostPkg,
                            WrapMode.WRAP_CALLBACK, "callback_reply", code);
                }
                return ok;
            } finally {
                if (rewritten != null) rewritten.recycle();
            }
        }
    }

    /**
     * Rebuild {@code src} with exact {@code from} package strings
     * replaced by {@code to} and binder objects wrapped per mode.
     * Returns null when nothing needs changing. The source parcel is
     * left untouched; binder/fd objects are copied with appendFrom so
     * their identities survive the rebuild.
     */
    private static Parcel rewrite(Parcel src, String from, String to,
                                  WrapMode mode, String stage, int code) {
        if (src == null || from == null || to == null || from.equals(to)) {
            return null;
        }
        int savedPosition = src.dataPosition();
        try {
            // marshall() refuses parcels containing binders, which is
            // exactly the broker-request shape; scan int32s in place.
            // Binder/fd object ranges are protected data: never read
            // int32s inside them.
            int[] objectOffsets = objectOffsets(src);
            if (objectOffsets == null && src.hasFileDescriptors()) {
                // Without object ranges we cannot tell binder/fd bytes
                // from string bytes; rewriting could corrupt the parcel.
                // Fail closed: forward unchanged.
                EngineDiag.log("compat", "stage=" + stage
                        + "_rewrite_skipped_no_offsets code=" + code);
                return null;
            }
            int objectSize = Process.is64Bit() ? 24 : 16;
            ParcelIdentityScanner.IntReader reader = offset -> {
                if (objectOffsets != null) {
                    for (int objectOffset : objectOffsets) {
                        if (offset >= objectOffset
                                && offset < objectOffset + objectSize) {
                            return 0;
                        }
                    }
                }
                src.setDataPosition(offset);
                return src.readInt();
            };
            List<ParcelIdentityScanner.Occurrence> strings =
                    ParcelIdentityScanner.find(reader, src.dataSize(), from);
            src.setDataPosition(savedPosition);
            List<BinderEvent> binders = binderEvents(src, mode, from, to);
            // A string match inside a binder object is a false positive.
            strings.removeIf(occ -> {
                for (BinderEvent event : binders) {
                    if (occ.start >= event.start && occ.start < event.end) {
                        return true;
                    }
                }
                return false;
            });
            if (strings.isEmpty() && binders.isEmpty()) return null;

            // Size-prefixed containers (SafeParcelable field/object
            // headers, Bundle lengths) encode the byte size of what
            // follows; shrinking a string field without adjusting
            // them corrupts the reader's seek. When the string is a
            // SafeParcelable field and the replacement is shorter,
            // pad the field back to its original size instead: the
            // reader seeks by field size and skips the padding, and
            // every enclosing size stays valid. Otherwise adjust
            // enclosing size headers by the delta.
            java.util.Map<Integer, Integer> intReplacements =
                    new java.util.HashMap<>();
            java.util.Map<ParcelIdentityScanner.Occurrence, Integer> padBytes =
                    new java.util.IdentityHashMap<>();
            for (ParcelIdentityScanner.Occurrence occ : strings) {
                int oldField = occ.end - occ.start;
                int newField = 4 + ParcelIdentityScanner.align4(
                        (to.length() + 1) * (occ.utf8 ? 1 : 2));
                boolean safeField = false;
                int prevHeader = 0;
                if (occ.start >= 4) {
                    prevHeader = reader.readIntAt(occ.start - 4);
                    // SafeParcelable field headers pack size and field
                    // id in opposite halves depending on the writer
                    // variant; either exact-size match marks a field
                    // whose reader seeks by size (padding is safe).
                    safeField = ((prevHeader >>> 16) == oldField
                            && (prevHeader & 0xffff) >= 1
                            && (prevHeader & 0xffff) < 1000)
                            || ((prevHeader & 0xffff) == oldField
                                    && (prevHeader >>> 16) < 1000);
                }
                // Per-occurrence detail is diagnostic only; gate it so
                // high-frequency external services do not flood the log.
                if (occ.start < 256) {
                    EngineDiag.log("compat", "stage=" + stage + "_occ code=" + code
                            + " start=" + occ.start + " oldField=" + oldField
                            + " newField=" + newField
                            + " safeField=" + safeField);
                }
                if (safeField && newField <= oldField) {
                    padBytes.put(occ, oldField - newField);
                    continue;
                }
                int delta = newField - oldField;
                if (delta == 0) continue;
                // Only adjust headers that are structurally certain:
                // Bundle length+magic, a SafeParcelable header whose
                // field is exactly a Bundle, a top-level SafeParcelable
                // object header spanning to the parcel end, or the
                // direct field header of this string. Loose pattern
                // matching here corrupts unrelated parcel words.
                for (int o = 0; o + 8 <= src.dataSize(); o += 4) {
                    if (reader.readIntAt(o + 4) == BUNDLE_MAGIC) {
                        int length = reader.readIntAt(o);
                        if (length > 0 && occ.start >= o + 8
                                && occ.start < o + 4 + length
                                && o + 4 + length <= src.dataSize()) {
                            intReplacements.merge(o, delta, Integer::sum);
                        }
                    }
                    int header = reader.readIntAt(o);
                    int headerSize = header >>> 16;
                    int fieldId = header & 0xffff;
                    boolean directField = o == occ.start - 4
                            && headerSize == oldField && fieldId >= 1;
                    boolean bundleField = fieldId >= 1 && fieldId < 1000
                            && o + 12 <= src.dataSize()
                            && reader.readIntAt(o + 8) == BUNDLE_MAGIC
                            && headerSize == 4 + reader.readIntAt(o + 4);
                    boolean objectHeader = fieldId == 0 && headerSize > 0
                            && o + 4 + headerSize == src.dataSize();
                    if ((directField || bundleField || objectHeader)
                            && occ.start >= o + 4
                            && occ.start < o + 4 + headerSize) {
                        intReplacements.merge(o, delta << 16, Integer::sum);
                    }
                    // Plain-size object header spanning to parcel end.
                    int plainSize = header;
                    if (plainSize > 0
                            && (o + plainSize == src.dataSize()
                                    || o + 4 + plainSize == src.dataSize())
                            && occ.start >= o + 4
                            && occ.start < src.dataSize()) {
                        intReplacements.merge(o, delta, Integer::sum);
                    }
                }
            }
            src.setDataPosition(savedPosition);

            List<Object> events = new ArrayList<>();
            events.addAll(strings);
            events.addAll(binders);
            for (java.util.Map.Entry<Integer, Integer> entry
                    : intReplacements.entrySet()) {
                int offset = entry.getKey();
                events.add(new IntEvent(offset,
                        reader.readIntAt(offset) + entry.getValue()));
            }
            src.setDataPosition(savedPosition);
            events.sort(Comparator.comparingInt(
                    e -> e instanceof ParcelIdentityScanner.Occurrence
                            ? ((ParcelIdentityScanner.Occurrence) e).start
                            : e instanceof BinderEvent
                                    ? ((BinderEvent) e).start
                                    : ((IntEvent) e).start));

            Parcel out = Parcel.obtain();
            int pos = 0;
            for (Object event : events) {
                int start;
                int end;
                if (event instanceof ParcelIdentityScanner.Occurrence) {
                    ParcelIdentityScanner.Occurrence occ =
                            (ParcelIdentityScanner.Occurrence) event;
                    start = occ.start;
                    end = occ.end;
                } else if (event instanceof BinderEvent) {
                    BinderEvent binder = (BinderEvent) event;
                    start = binder.start;
                    end = binder.end;
                } else {
                    IntEvent intEvent = (IntEvent) event;
                    start = intEvent.start;
                    end = intEvent.start + 4;
                }
                if (start < pos) continue;
                if (start > pos) out.appendFrom(src, pos, start - pos);
                if (event instanceof ParcelIdentityScanner.Occurrence) {
                    ParcelIdentityScanner.Occurrence occ =
                            (ParcelIdentityScanner.Occurrence) event;
                    if (occ.utf8) {
                        writeString8Field(out, to);
                    } else {
                        out.writeString(to);
                    }
                    Integer pad = padBytes.get(occ);
                    if (pad != null) {
                        for (int i = 0; i < pad; i += 4) out.writeInt(0);
                    }
                } else if (event instanceof BinderEvent) {
                    out.writeStrongBinder(((BinderEvent) event).wrapped);
                } else {
                    out.writeInt(((IntEvent) event).value);
                }
                pos = end;
            }
            if (pos < src.dataSize()) {
                out.appendFrom(src, pos, src.dataSize() - pos);
            }
            out.setDataPosition(0);
            if (!strings.isEmpty()) {
                EngineDiag.log("compat", "stage=" + stage
                        + " code=" + code + " strings=" + strings.size()
                        + " binders=" + binders.size());
            }
            return out;
        } catch (Throwable e) {
            // Absorption must never break the transaction itself; fall
            // back to the original parcel.
            EngineDiag.log("compat", "stage=" + stage + "_rewrite_failed code="
                    + code, e);
            return null;
        } finally {
            try {
                src.setDataPosition(savedPosition);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void rewriteInPlace(Parcel parcel, String from, String to,
                                       WrapMode mode, String stage, int code) {
        Parcel rewritten = rewrite(parcel, from, to, mode, stage, code);
        if (rewritten == null) return;
        try {
            parcel.setDataSize(0);
            parcel.appendFrom(rewritten, 0, rewritten.dataSize());
            parcel.setDataPosition(0);
        } catch (Throwable e) {
            EngineDiag.log("compat", "stage=" + stage + "_inplace_failed code="
                    + code, e);
        } finally {
            rewritten.recycle();
        }
    }

    private static final class IntEvent {
        final int start;
        final int value;

        IntEvent(int start, int value) {
            this.start = start;
            this.value = value;
        }
    }

    private static final class BinderEvent {
        final int start;
        final int end;
        final IBinder wrapped;

        BinderEvent(int start, int end, IBinder wrapped) {
            this.start = start;
            this.end = end;
            this.wrapped = wrapped;
        }
    }

    private static List<BinderEvent> binderEvents(Parcel src,
                                                  WrapMode mode,
                                                  String from, String to) {
        List<BinderEvent> out = new ArrayList<>();
        if (mode == WrapMode.NONE) return out;
        int[] offsets = objectOffsets(src);
        if (offsets == null) return out;
        int objectSize = Process.is64Bit() ? 24 : 16;
        int savedPosition = src.dataPosition();
        try {
            for (int offset : offsets) {
                if (offset < 0 || offset + objectSize > src.dataSize()) continue;
                // Object bytes are protected data; readStrongBinder is
                // the sanctioned way to materialize the object and
                // answers null for non-binder objects (fds).
                src.setDataPosition(offset);
                IBinder binder = src.readStrongBinder();
                if (binder == null || binder instanceof ExternalBinder
                        || binder instanceof CallbackBinder) {
                    continue;
                }
                // from/to swap with direction: request parcels rewrite
                // guest->host and wrap guest callbacks; reply/callback
                // parcels rewrite host->guest and wrap service binders.
                IBinder wrapped = mode == WrapMode.WRAP_CALLBACK
                        ? wrapCallback(binder, from, to)
                        : wrapExternal(binder, to, from);
                if (wrapped != null && wrapped != binder) {
                    out.add(new BinderEvent(offset, offset + objectSize, wrapped));
                }
            }
        } catch (Throwable ignored) {
            out.clear();
        } finally {
            try {
                src.setDataPosition(savedPosition);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static Method sWriteString8;
    private static boolean sWriteString8Resolved;

    /** Parcel.writeString8 is hidden API; fall back to raw field bytes. */
    private static void writeString8Field(Parcel out, String value) {
        try {
            if (!sWriteString8Resolved) {
                sWriteString8Resolved = true;
                try {
                    sWriteString8 = Parcel.class.getDeclaredMethod(
                            "writeString8", String.class);
                    sWriteString8.setAccessible(true);
                } catch (Throwable ignored) {
                    sWriteString8 = null;
                }
            }
            if (sWriteString8 != null) {
                sWriteString8.invoke(out, value);
                return;
            }
        } catch (Throwable ignored) {
            sWriteString8 = null;
        }
        int n = value.length();
        int fieldBytes = 4 + ParcelIdentityScanner.align4(n + 1);
        byte[] raw = new byte[fieldBytes];
        raw[0] = (byte) n;
        raw[1] = (byte) (n >> 8);
        raw[2] = (byte) (n >> 16);
        raw[3] = (byte) (n >> 24);
        for (int i = 0; i < n; i++) raw[4 + i] = (byte) value.charAt(i);
        Parcel temp = Parcel.obtain();
        try {
            temp.unmarshall(raw, 0, raw.length);
            out.appendFrom(temp, 0, raw.length);
        } finally {
            temp.recycle();
        }
    }

    private static Method sGetObjectOffsets;
    private static boolean sGetObjectOffsetsResolved;

    private static int[] objectOffsets(Parcel parcel) {
        try {
            if (!sGetObjectOffsetsResolved) {
                sGetObjectOffsetsResolved = true;
                try {
                    sGetObjectOffsets =
                            Parcel.class.getDeclaredMethod("getObjectOffsets");
                    sGetObjectOffsets.setAccessible(true);
                } catch (Throwable ignored) {
                    sGetObjectOffsets = null;
                }
            }
            if (sGetObjectOffsets == null) return null;
            Object result = sGetObjectOffsets.invoke(parcel);
            return result instanceof int[] ? (int[]) result : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
