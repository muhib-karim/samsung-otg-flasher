import { describe, it, expect } from "vitest";
import golden from "../../../spec/fixtures/loke-golden.json";
import {
  HANDSHAKE_REQUEST,
  HANDSHAKE_EXPECTED,
  LOKE_CONTROL_PACKET_SIZE,
  PIT_MAGIC,
  encodeBeginSession,
  encodePitDumpRequest,
  encodePitPartRequest,
  encodePitEndTransfer,
  encodeEndSession,
  decodeResponse,
  buildSyntheticPit,
  parsePit,
  pitPartitionCapacityBytes,
  parseSamsungBuild,
  validateAntiRollback,
  validateAndroid12FirmwareBaseline,
  validateStockRestorePackage,
  inspectTarHeader,
  alignSliceSize,
  encodeTotalBytes,
  LokeReadOnlyClient,
  LokeControlledWriter,
  LokeProtocolError,
  type UsbBulkTransport,
} from "../src/index.js";

function toHex(bytes: Uint8Array, len = bytes.length): string {
  return Array.from(bytes.slice(0, len))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function fromHex(hex: string): Uint8Array {
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

describe("loke-protocol golden packet framing", () => {
  it("matches golden handshake bytes", () => {
    expect(toHex(HANDSHAKE_REQUEST)).toBe(golden.handshake.requestHex);
    expect(toHex(HANDSHAKE_EXPECTED)).toBe(golden.handshake.expectedResponseHex);
  });

  it("encodes 1024-byte zero-padded LE control packets", () => {
    const cases: Array<[Uint8Array, string]> = [
      [encodeBeginSession(), golden.controlPackets.beginSessionPrefixHex],
      [encodePitDumpRequest(), golden.controlPackets.pitDumpRequestPrefixHex],
      [encodePitPartRequest(0), golden.controlPackets.pitPart0RequestPrefixHex],
      [encodePitPartRequest(3), golden.controlPackets.pitPart3RequestPrefixHex],
      [encodePitEndTransfer(), golden.controlPackets.pitEndTransferPrefixHex],
      [encodeEndSession(false), golden.controlPackets.endSessionNoRebootPrefixHex],
      [encodeEndSession(true), golden.controlPackets.endSessionRebootPrefixHex],
    ];
    for (const [pkt, expectedPrefix] of cases) {
      expect(pkt.byteLength).toBe(LOKE_CONTROL_PACKET_SIZE);
      expect(toHex(pkt, expectedPrefix.length / 2)).toBe(expectedPrefix);
      // Remaining padding must be zero
      for (let i = expectedPrefix.length / 2; i < pkt.byteLength; i++) {
        expect(pkt[i]).toBe(0);
      }
    }
  });

  it("decodes 8-byte LE response frames and rejects short or mismatched frames", () => {
    const sess = decodeResponse(fromHex(golden.responses.beginSessionLokeV3Hex), 0x64);
    expect(sess.responseType).toBe(0x64);
    expect(sess.value >>> 16).toBe(3);

    const pit = decodeResponse(fromHex(golden.responses.pitDumpSize292Hex), 0x65);
    expect(pit.value).toBe(292);

    expect(() => decodeResponse(new Uint8Array(4), 0x64)).toThrow(LokeProtocolError);
    expect(() => decodeResponse(fromHex(golden.responses.pitEndOkHex), 0x64)).toThrow(LokeProtocolError);
  });
});

describe("PIT binary parser & safety bounds", () => {
  it("round-trips golden PIT entries cleanly", () => {
    const raw = buildSyntheticPit(golden.pitSample.expectedEntries);
    expect(raw.byteLength).toBe(28 + 2 * 132);
    expect(toHex(raw, 4)).toBe(golden.pitSample.magicHex);

    const parsed = parsePit(raw);
    expect(parsed.magic).toBe(PIT_MAGIC);
    expect(parsed.entries).toHaveLength(2);
    expect(parsed.entries[0]?.partitionName).toBe("BOOT");
    expect(parsed.entries[0]?.flashFilename).toBe("boot.img");
    expect(parsed.entries[1]?.partitionName).toBe("RECOVERY");
    expect(parsed.entries[1]?.blockCount).toBe(20480);
  });

  it("rejects corrupt magic, truncated headers, and truncated entries", () => {
    expect(() => parsePit(new Uint8Array(10))).toThrow(LokeProtocolError);
    const badMagic = new Uint8Array(28);
    expect(() => parsePit(badMagic)).toThrow(LokeProtocolError);
    const raw = buildSyntheticPit(golden.pitSample.expectedEntries);
    expect(() => parsePit(raw.slice(0, 100))).toThrow(LokeProtocolError);
  });
});

describe("LokeReadOnlyClient full mock session", () => {
  it("executes handshake -> beginSession -> multi-chunk dumpPit -> endSession", async () => {
    const syntheticPit = buildSyntheticPit([
      ...golden.pitSample.expectedEntries,
      {
        binaryType: 0,
        deviceType: 8,
        identifier: 3,
        attributes: 5,
        updateAttributes: 1,
        blockSizeOrOffset: 37888,
        blockCount: 1048576,
        partitionName: "SYSTEM",
        flashFilename: "system.img.ext4",
        fotaFilename: "",
      },
      {
        binaryType: 0,
        deviceType: 8,
        identifier: 4,
        attributes: 5,
        updateAttributes: 0,
        blockSizeOrOffset: 1086464,
        blockCount: 65536,
        partitionName: "VENDOR",
        flashFilename: "vendor.img",
        fotaFilename: "",
      },
    ]);
    // 28 + 4*132 = 556 bytes -> spans 2 chunks (500 + 56 bytes)
    expect(syntheticPit.byteLength).toBe(556);

    const pitSizeResp = new Uint8Array(8);
    new DataView(pitSizeResp.buffer).setUint32(0, 0x65, true);
    new DataView(pitSizeResp.buffer).setUint32(4, syntheticPit.byteLength, true);

    const responses: Uint8Array[] = [
      fromHex(golden.handshake.expectedResponseHex),
      fromHex(golden.responses.beginSessionLokeV3Hex),
      pitSizeResp,
      syntheticPit.slice(0, 500),
      syntheticPit.slice(500, 556),
      fromHex(golden.responses.pitEndOkHex),
      fromHex(golden.responses.endSessionOkHex),
    ];

    const sent: Uint8Array[] = [];
    const transport: UsbBulkTransport = {
      async bulkOut(data) {
        sent.push(new Uint8Array(data));
        return data.byteLength;
      },
      async bulkIn() {
        const next = responses.shift();
        if (!next) throw new Error("Unexpected bulkIn");
        return next;
      },
    };

    const client = new LokeReadOnlyClient(transport);
    await client.handshake();
    const session = await client.beginSession();
    expect(session.protocolVersion).toBe(3);

    const pitResult = await client.dumpPit();
    expect(pitResult.raw.byteLength).toBe(556);
    expect(pitResult.parsed.entries.map((e) => e.partitionName)).toEqual([
      "BOOT",
      "RECOVERY",
      "SYSTEM",
      "VENDOR",
    ]);

    await client.endSession(false);
    expect(sent).toHaveLength(7);

    // Verify endSession(true) ALWAYS sends (0x67, 0x00) CloseConnection BEFORE (0x67, 0x01) RebootDevice
    responses.push(fromHex(golden.responses.endSessionOkHex));
    const beforeRebootLen = sent.length;
    await client.endSession(true);
    expect(sent.length - beforeRebootLen).toBe(2);
    expect(new DataView(sent[beforeRebootLen]!.buffer).getUint32(4, true)).toBe(0);
    expect(new DataView(sent[beforeRebootLen + 1]!.buffer).getUint32(4, true)).toBe(1);
  });

  it("throws typed error when handshake response is not LOKE", async () => {
    const transport: UsbBulkTransport = {
      async bulkOut(d) { return d.byteLength; },
      async bulkIn() { return new TextEncoder().encode("NOPE"); },
    };
    const client = new LokeReadOnlyClient(transport);
    await expect(client.handshake()).rejects.toThrow(LokeProtocolError);
  });
});

describe("Samsung anti-rollback & tar header safety validator", () => {
  it("matches all golden anti-rollback test cases", () => {
    for (const tc of golden.antiRollbackCases) {
      const res = validateAntiRollback(tc.deviceBuild, tc.firmwareBuild);
      expect(res.safe, tc.name).toBe(tc.expectedSafe);
      expect(res.device.binaryRevision, tc.name).toBe(tc.expectedDeviceBit);
      expect(res.firmware.binaryRevision, tc.name).toBe(tc.expectedFirmwareBit);
    }
  });

  it("parses Samsung build metadata accurately", () => {
    const parsed = parseSamsungBuild("G975FXXSGHWC1");
    expect(parsed.modelPrefix).toBe("G975F");
    expect(parsed.binaryRevisionChar).toBe("G");
    expect(parsed.binaryRevision).toBe(16);
  });

  it("inspects USTAR tar archive headers and matches PIT flash filenames", () => {
    // Build a valid 512-byte USTAR header for recovery.img
    const hdr = new Uint8Array(1024);
    const enc = new TextEncoder();
    hdr.set(enc.encode("recovery.img"), 0);
    hdr.set(enc.encode("0000644\0"), 100);
    hdr.set(enc.encode("00000001000\0"), 124); // 512 bytes octal
    hdr[156] = "0".charCodeAt(0);
    hdr.set(enc.encode("ustar\0"), 257);
    // Compute USTAR header checksum
    hdr.fill(0x20, 148, 156);
    let sum = 0;
    for (let i = 0; i < 512; i++) sum += hdr[i]!;
    hdr.set(enc.encode(sum.toString(8).padStart(6, "0") + "\0 "), 148);

    const pit = parsePit(buildSyntheticPit(golden.pitSample.expectedEntries));
    const report = inspectTarHeader(hdr, pit);
    expect(report.isValidUstar).toBe(true);
    expect(report.entries).toHaveLength(1);
    expect(report.entries[0]?.name).toBe("recovery.img");
    expect(report.entries[0]?.matchedPartition).toBe("RECOVERY");
  });

  it("computes true UFS 4096B PIT capacity, normalizes SM-, enforces A12 baseline, and blocks HOME_CSC & SBOOT", async () => {
    const pit = parsePit(buildSyntheticPit(golden.pitSample.expectedEntries));
    expect(pitPartitionCapacityBytes(pit.entries[1]!)).toBe(20480 * 4096);
    expect(alignSliceSize(50_000)).toBe(0x20000);
    expect(encodeTotalBytes(5_368_709_120n).byteLength).toBe(1024);

    expect(validateAntiRollback("SM-G975FXXSGHWC1", "G975FXXSGHWC2").safe).toBe(true);
    expect(validateAndroid12FirmwareBaseline("12", "G975FXXSGHWC1", "beyond2lte").meetsBaseline).toBe(true);
    expect(validateAndroid12FirmwareBaseline("11", "G975FXXS9EUB1", "beyond2lte").meetsBaseline).toBe(false);
    expect(
      validateStockRestorePackage(["BL_G975F.tar.md5", "HOME_CSC_OXM.tar.md5"], true).safe,
    ).toBe(false);

    const transport: UsbBulkTransport = {
      async bulkOut(d) { return d.byteLength; },
      async bulkIn() { return new Uint8Array(8); },
    };
    const writer = new LokeControlledWriter(transport);
    const sess = { protocolVersion: 3, rawResult: 0x00038000, lz4Supported: true };
    await expect(
      writer.flashAllowedPartition({
        session: sess,
        pit,
        partitionName: "SBOOT",
        imageBytes: new Uint8Array(1024),
      }),
    ).rejects.toThrow(/hard-brick protection/);

    const dryRes = await writer.flashAllowedPartition({
      session: sess,
      pit,
      partitionName: "RECOVERY",
      imageBytes: new Uint8Array(4096),
      dryRun: true,
    });
    expect(dryRes.dryRun).toBe(true);
    expect(dryRes.partitionName).toBe("RECOVERY");
  });
});
