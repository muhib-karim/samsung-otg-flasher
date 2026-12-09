import type { UsbBulkTransport } from "@samsung-otg-flasher/loke-protocol";

export type RebootTarget = "download" | "recovery" | "bootloader" | "fastboot" | "normal";

export type AdbRebootStatus =
  | "CONNECTING"
  | "AWAITING_ADB_RSA_CONFIRMATION"
  | "CONNECTED"
  | "REBOOT_SENT";

export const ADB_CMD_CNXN = 0x4e584e43; // "CNXN"
export const ADB_CMD_AUTH = 0x48545541; // "AUTH"
export const ADB_CMD_OPEN = 0x4e45504f; // "OPEN"
export const ADB_CMD_OKAY = 0x59414b4f; // "OKAY"
export const ADB_CMD_CLSE = 0x45534c43; // "CLSE"
export const ADB_CMD_WRTE = 0x45545257; // "WRTE"

export const ADB_AUTH_TOKEN = 1;
export const ADB_AUTH_SIGNATURE = 2;
export const ADB_AUTH_RSAPUBLICKEY = 3;

export const ADB_VERSION = 0x01000001;
export const ADB_MAXDATA = 256 * 1024;
export const ADB_HEADER_SIZE = 24;

export interface AdbMessage {
  command: number;
  arg0: number;
  arg1: number;
  dataLength: number;
  dataChecksum: number;
  magic: number;
  payload: Uint8Array;
}

export interface EncodedAdbMessage {
  header: Uint8Array;
  payload: Uint8Array;
}

export function adbPayloadChecksum(payload: Uint8Array): number {
  let sum = 0;
  for (let i = 0; i < payload.byteLength; i++) {
    sum = (sum + payload[i]!) >>> 0;
  }
  return sum;
}

export function encodeAdbMessage(
  command: number,
  arg0: number,
  arg1: number,
  payload: Uint8Array,
): EncodedAdbMessage {
  const header = new Uint8Array(ADB_HEADER_SIZE);
  const view = new DataView(header.buffer);
  view.setUint32(0, command >>> 0, true);
  view.setUint32(4, arg0 >>> 0, true);
  view.setUint32(8, arg1 >>> 0, true);
  view.setUint32(12, payload.byteLength >>> 0, true);
  view.setUint32(16, adbPayloadChecksum(payload), true);
  view.setUint32(20, (command ^ 0xffffffff) >>> 0, true);
  return { header, payload };
}

export function decodeAdbMessage(header: Uint8Array, payload: Uint8Array): AdbMessage {
  if (header.byteLength < ADB_HEADER_SIZE) {
    throw new Error(`Short ADB header: ${header.byteLength} bytes`);
  }
  const view = new DataView(header.buffer, header.byteOffset, header.byteLength);
  const command = view.getUint32(0, true);
  const arg0 = view.getUint32(4, true);
  const arg1 = view.getUint32(8, true);
  const dataLength = view.getUint32(12, true);
  const dataChecksum = view.getUint32(16, true);
  const magic = view.getUint32(20, true);

  if (((command ^ 0xffffffff) >>> 0) !== magic) {
    throw new Error(`Invalid ADB magic: command=0x${command.toString(16)} magic=0x${magic.toString(16)}`);
  }
  if (payload.byteLength !== dataLength) {
    throw new Error(`ADB payload size mismatch: expected ${dataLength}, got ${payload.byteLength}`);
  }
  return { command, arg0, arg1, dataLength, dataChecksum, magic, payload };
}

export function rebootStreamTarget(target: RebootTarget): string {
  return target === "normal" ? "reboot:\0" : `reboot:${target}\0`;
}

export interface AdbClientOptions {
  signToken: (token: Uint8Array) => Promise<Uint8Array>;
  getPublicKeyBytes: () => Promise<Uint8Array>;
  onStatus?: (status: AdbRebootStatus) => void;
  timeoutMs?: number;
}

export interface AdbRebootResult {
  status: "REBOOT_SENT";
  target: RebootTarget;
  deviceBanner: string;
}

export class AdbRebootClient {
  private readonly timeoutMs: number;

  constructor(
    private readonly transport: UsbBulkTransport,
    private readonly options: AdbClientOptions,
  ) {
    this.timeoutMs = options.timeoutMs ?? 45000;
  }

  private async send(command: number, arg0: number, arg1: number, payload: Uint8Array): Promise<void> {
    const frame = encodeAdbMessage(command, arg0, arg1, payload);
    await this.transport.bulkOut(frame.header, this.timeoutMs);
    if (frame.payload.byteLength > 0) {
      await this.transport.bulkOut(frame.payload, this.timeoutMs);
    }
  }

  private async recv(): Promise<AdbMessage> {
    const header = await this.transport.bulkIn(ADB_HEADER_SIZE, this.timeoutMs);
    if (header.byteLength < ADB_HEADER_SIZE) {
      throw new Error(`Truncated ADB header (${header.byteLength} bytes)`);
    }
    const dataLength = new DataView(header.buffer, header.byteOffset, header.byteLength).getUint32(12, true);
    const payload =
      dataLength > 0 ? await this.transport.bulkIn(dataLength, this.timeoutMs) : new Uint8Array(0);
    return decodeAdbMessage(header, payload);
  }

  async reboot(target: RebootTarget): Promise<AdbRebootResult> {
    this.options.onStatus?.("CONNECTING");
    const banner = new TextEncoder().encode("host::features=stat_v2,shell_v2\0");
    await this.send(ADB_CMD_CNXN, ADB_VERSION, ADB_MAXDATA, banner);

    let signedOnce = false;
    let deviceBanner = "";

    for (let step = 0; step < 6; step++) {
      const msg = await this.recv();
      if (msg.command === ADB_CMD_CNXN) {
        deviceBanner = new TextDecoder("ascii").decode(msg.payload).replace(/\0+$/, "");
        this.options.onStatus?.("CONNECTED");
        break;
      }
      if (msg.command === ADB_CMD_AUTH && msg.arg0 === ADB_AUTH_TOKEN) {
        if (!signedOnce) {
          signedOnce = true;
          this.options.onStatus?.("AWAITING_ADB_RSA_CONFIRMATION");
          const sig = await this.options.signToken(msg.payload);
          await this.send(ADB_CMD_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
        } else {
          this.options.onStatus?.("AWAITING_ADB_RSA_CONFIRMATION");
          const pub = await this.options.getPublicKeyBytes();
          await this.send(ADB_CMD_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pub);
        }
        continue;
      }
      throw new Error(`Unexpected ADB handshake command: 0x${msg.command.toString(16)}`);
    }

    if (!deviceBanner) {
      throw new Error("ADB handshake failed: did not receive CNXN from target device");
    }

    const streamPayload = new TextEncoder().encode(rebootStreamTarget(target));
    await this.send(ADB_CMD_OPEN, 1, 0, streamPayload);

    // Target may reply OKAY or disconnect immediately as it reboots
    try {
      const reply = await this.recv();
      if (reply.command !== ADB_CMD_OKAY && reply.command !== ADB_CMD_CLSE) {
        throw new Error(`Unexpected ADB OPEN reply: 0x${reply.command.toString(16)}`);
      }
    } catch {
      // Immediate USB disconnect during reboot is expected on some Samsung builds
    }

    this.options.onStatus?.("REBOOT_SENT");
    return { status: "REBOOT_SENT", target, deviceBanner };
  }
}
