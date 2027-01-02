/** Random lowercase hexadecimal bytes. getRandomValues works on plain HTTP, while randomUUID does not. */
export function randomHexId(bytes = 16): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(bytes)), b => b.toString(16).padStart(2, '0')).join('');
}
