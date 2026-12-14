// Runs every bundled sample and its expected values through the JavaScript port.
import { readFile } from "node:fs/promises";
import { SmsParser, mismatches } from "./smsparser.mjs";

const parser = await SmsParser.default();
const samples = JSON.parse(await readFile(new URL("../../src/main/resources/template-samples.json", import.meta.url), "utf8"));
let bad = 0;
for (const s of samples) {
  const r = parser.parseSample(s);
  const problems = !r.parsed ? [`not parsed: ${r.reason} ${r.detail ?? ""}`]
    : r.templateId !== s.templateId ? [`went to ${r.templateId}`]
    : mismatches(s.expected || {}, r);
  if (problems.length) {
    bad++;
    console.log(`${s.templateId}: ${problems.join("; ")}\n  ${s.body}`);
  }
}
console.log(`JavaScript port: ${samples.length - bad} of ${samples.length} samples pass.`);
process.exit(bad ? 1 : 0);
