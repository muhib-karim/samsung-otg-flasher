import { fastAdbPayloadChecksum, type UsbBulkTransport } from "@universal-android-flasher/loke-protocol";

export type RebootTarget = "download" | "recovery" | "bootloader" | "fastboot" | "normal";
export type AdbRebootStatus = "CONNECTING" | "AWAITING_ADB_RSA_CONFIRMATION" | "CONNECTED" | "REBOOT_SENT";

export const ADB_CMD_CNXN = 0x4e584e43, ADB_CMD_AUTH = 0x48545541, ADB_CMD_OPEN = 0x4e45504f;
export const ADB_CMD_OKAY = 0x59414b4f, ADB_CMD_CLSE = 0x45534c43, ADB_CMD_WRTE = 0x45545257;
export const ADB_AUTH_TOKEN = 1, ADB_AUTH_SIGNATURE = 2, ADB_AUTH_RSAPUBLICKEY = 3;
export const ADB_VERSION = 0x01000001, ADB_MAXDATA = 256 * 1024, ADB_HEADER_SIZE = 24;

export interface AdbMessage { command: number; arg0: number; arg1: number; dataLength: number; dataChecksum: number; magic: number; payload: Uint8Array; }
export interface EncodedAdbMessage { header: Uint8Array; payload: Uint8Array; }
export interface AdbClientOptions {
  signToken: (token: Uint8Array) => Promise<Uint8Array>;
  getPublicKeyBytes: () => Promise<Uint8Array>;
  onStatus?: (status: AdbRebootStatus) => void;
  timeoutMs?: number;
}
export interface AdbRebootResult { status: "REBOOT_SENT"; target: RebootTarget; deviceBanner: string; }

const ENC = new TextEncoder();
const ASCII = new TextDecoder("ascii");

const EMPTY_BYTES = new Uint8Array(0);

export function adbPayloadChecksum(payload: Uint8Array): number {
  return fastAdbPayloadChecksum(payload);
}

export function encodeAdbMessage(command: number, arg0: number, arg1: number, payload: Uint8Array): EncodedAdbMessage {
  const header = new Uint8Array(ADB_HEADER_SIZE);
  const v = new DataView(header.buffer);
  [command, arg0, arg1, payload.byteLength, adbPayloadChecksum(payload), command ^ 0xffffffff].forEach((w, i) => v.setUint32(i * 4, w >>> 0, true));
  return { header, payload };
}

export function decodeAdbMessage(header: Uint8Array, payload: Uint8Array): AdbMessage {
  if (header.byteLength < ADB_HEADER_SIZE) throw new Error(`Short ADB header: ${header.byteLength} B`);
  const v = new DataView(header.buffer, header.byteOffset, header.byteLength);
  const [command, arg0, arg1, dataLength, dataChecksum, magic] = [0, 4, 8, 12, 16, 20].map((o) => v.getUint32(o, true)) as [number, number, number, number, number, number];
  if (((command ^ 0xffffffff) >>> 0) !== magic) throw new Error(`Invalid ADB magic: cmd=0x${command.toString(16)} magic=0x${magic.toString(16)}`);
  if (payload.byteLength !== dataLength) throw new Error(`ADB payload size mismatch: expected ${dataLength}, got ${payload.byteLength}`);
  return { command, arg0, arg1, dataLength, dataChecksum, magic, payload };
}

export const rebootStreamTarget = (target: RebootTarget): string => (target === "normal" ? "reboot:\0" : `reboot:${target}\0`);

export class BufferedUsbReader {
  private buf: Uint8Array = new Uint8Array(0);
  private off = 0;
  constructor(private readonly transport: UsbBulkTransport) {}

  async readExact(length: number, timeoutMs: number): Promise<Uint8Array> {
    if (length === 0) return EMPTY_BYTES;
    const out = new Uint8Array(length);
    const deadline = Date.now() + Math.max(timeoutMs, 1);
    let emptyReads = 0;
    for (let filled = 0; filled < length; ) {
      const avail = this.buf.byteLength - this.off;
      if (avail > 0) {
        const take = Math.min(avail, length - filled);
        out.set(this.buf.subarray(this.off, this.off + take), filled);
        this.off += take; filled += take;
      } else {
        const rem = Math.max(1, deadline - Date.now());
        const chunk = await this.transport.bulkIn(Math.max(512, length - filled), rem);
        if (chunk.byteLength === 0) {
          emptyReads++;
          if (Date.now() >= deadline || emptyReads >= 64) {
            throw new Error(`USB read timed out after ${timeoutMs}ms (received ${filled}/${length} bytes)`);
          }
          continue;
        }
        emptyReads = 0;
        this.buf = chunk; this.off = 0;
      }
    }
    return out;
  }
}

export class AdbTransportSession {
  protected readonly reader: BufferedUsbReader;
  protected readonly timeoutMs: number;
  constructor(protected readonly transport: UsbBulkTransport, protected readonly options: AdbClientOptions, defaultTimeout = 45000) {
    this.reader = new BufferedUsbReader(transport);
    this.timeoutMs = options.timeoutMs ?? defaultTimeout;
  }

  protected async send(cmd: number, arg0: number, arg1: number, payload: Uint8Array, t = this.timeoutMs): Promise<void> {
    const f = encodeAdbMessage(cmd, arg0, arg1, payload);
    await this.transport.bulkOut(f.header, t);
    if (f.payload.byteLength > 0) {
      await this.transport.bulkOut(f.payload, t);
      if (f.payload.byteLength % 512 === 0 && this.transport.sendZlp) await this.transport.sendZlp(t);
    }
  }

  protected async recv(t = this.timeoutMs): Promise<AdbMessage> {
    const hdr = await this.reader.readExact(ADB_HEADER_SIZE, t);
    const len = new DataView(hdr.buffer, hdr.byteOffset, hdr.byteLength).getUint32(12, true);
    return decodeAdbMessage(hdr, len > 0 ? await this.reader.readExact(len, t) : EMPTY_BYTES);
  }

  protected async connect(maxSteps = 12): Promise<{ banner: string; peerMaxData: number }> {
    this.options.onStatus?.("CONNECTING");
    await this.send(ADB_CMD_CNXN, ADB_VERSION, ADB_MAXDATA, ENC.encode("host::features=stat_v2,shell_v2\0"));
    let signed = false;
    for (let i = 0; i < maxSteps; i++) {
      const m = await this.recv();
      if (m.command === ADB_CMD_CNXN) {
        this.options.onStatus?.("CONNECTED");
        return { banner: ASCII.decode(m.payload).replace(/\0+$/, ""), peerMaxData: m.arg1 >= 4096 && m.arg1 <= ADB_MAXDATA ? m.arg1 : 4096 };
      }
      if (m.command === ADB_CMD_AUTH && m.arg0 === ADB_AUTH_TOKEN) {
        this.options.onStatus?.("AWAITING_ADB_RSA_CONFIRMATION");
        if (!signed) { signed = true; await this.send(ADB_CMD_AUTH, ADB_AUTH_SIGNATURE, 0, await this.options.signToken(m.payload)); }
        else await this.send(ADB_CMD_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, await this.options.getPublicKeyBytes());
        continue;
      }
      if (m.command === ADB_CMD_CLSE || m.command === ADB_CMD_OKAY || m.command === ADB_CMD_WRTE) continue;
      throw new Error(`Unexpected ADB handshake command: 0x${m.command.toString(16)}`);
    }
    throw new Error("ADB handshake failed: did not receive CNXN from target device");
  }
}

export class AdbRebootClient extends AdbTransportSession {
  async reboot(target: RebootTarget): Promise<AdbRebootResult> {
    const { banner } = await this.connect(6);
    await this.send(ADB_CMD_OPEN, 1, 0, ENC.encode(rebootStreamTarget(target)));
    try {
      const reply = await this.recv();
      if (reply.command !== ADB_CMD_OKAY && reply.command !== ADB_CMD_CLSE) throw new Error(`Unexpected ADB OPEN reply: 0x${reply.command.toString(16)}`);
    } catch { /* Immediate USB disconnect during reboot is expected */ }
    this.options.onStatus?.("REBOOT_SENT");
    return { status: "REBOOT_SENT", target, deviceBanner: banner };
  }
}
