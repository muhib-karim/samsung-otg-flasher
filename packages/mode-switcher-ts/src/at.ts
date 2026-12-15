import type { UsbBulkTransport } from "@universal-android-flasher/loke-protocol";

export type AtResponseKind = "OK" | "AT_COMMAND_REJECTED_CME_ERROR" | "ERROR" | "UNKNOWN";
export interface ParsedAtResponse { kind: AtResponseKind; raw: string; fields?: Record<string, string>; }
export interface SamsungAtProbeResult { alive: boolean; model: string | null; firmwareVersion: string | null; rebootStatus: AtResponseKind | "NOT_REQUESTED"; }

export const AT_REBOOT_DOWNLOAD_CMD = "AT+SUDDLMOD=0,0\r";
const ENC = new TextEncoder();
const DEC = new TextDecoder("ascii");

export const buildAtCommand = (command: string): Uint8Array => ENC.encode(`${command.replace(/[\r\n]+$/g, "")}\r\n`);
export const buildAtRebootDownloadCommand = (): Uint8Array => ENC.encode(AT_REBOOT_DOWNLOAD_CMD);

export function parseAtResponse(raw: string): ParsedAtResponse {
  if (/\+CME ERROR/i.test(raw)) return { kind: "AT_COMMAND_REJECTED_CME_ERROR", raw };
  const fields: Record<string, string> = {};
  for (const m of raw.matchAll(/([A-Z0-9_]+)\(([^)]*)\)/g)) fields[m[1]!] = m[2]!;
  if (/\bOK\b/.test(raw)) return { kind: "OK", raw, fields: Object.keys(fields).length ? fields : undefined };
  return { kind: /\bERROR\b/.test(raw) ? "ERROR" : "UNKNOWN", raw };
}

export async function probeSamsungAtModem(transport: UsbBulkTransport, attemptDownloadReboot = false, timeoutMs = 3000): Promise<SamsungAtProbeResult> {
  const send = async (cmd: string, len = 512) => {
    await transport.bulkOut(buildAtCommand(cmd), timeoutMs);
    return parseAtResponse(DEC.decode(await transport.bulkIn(len, timeoutMs)));
  };
  if ((await send("AT")).kind !== "OK") return { alive: false, model: null, firmwareVersion: null, rebootStatus: "NOT_REQUESTED" };
  const info = await send("AT+DEVCONINFO", 1024);
  const rebootStatus = attemptDownloadReboot ? (await send("AT+FUS?")).kind : "NOT_REQUESTED";
  return { alive: true, model: info.fields?.MN ?? null, firmwareVersion: info.fields?.VER ?? null, rebootStatus };
}
