/** Inventory quantities have up to three decimal places. Keep totals exact for BIGINT-sized batches. */
export function sumQuantities(values: readonly (string | number)[]): string {
  let thousandths = 0n;
  for (const value of values) {
    const [whole, fraction = ""] = String(value).split(".");
    thousandths += BigInt(whole) * 1000n + BigInt(fraction.padEnd(3, "0"));
  }
  const fraction = String(thousandths % 1000n)
    .padStart(3, "0")
    .replace(/0+$/, "");
  return String(thousandths / 1000n) + (fraction ? "." + fraction : "");
}
