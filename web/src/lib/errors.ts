/** A message fit to show the user, mapped from the status code. No imports. */

export const UNREACHABLE = "Couldn't reach the server.";

export function messageFor(status: number, serverMessage: string | undefined, signingIn = false): string {
  const msg = serverMessage?.trim() || undefined;
  if (status === 401 && signingIn) return "Wrong username or password.";
  if (status === 401) return "You were signed out. Sign in again.";
  if (status === 429) return "Too many attempts. Wait a minute and try again.";
  if (status === 403) return msg ?? "You can only view this.";
  if (status === 404) return msg ?? "That is gone or not shared with you.";
  if (status >= 500) return `The server had a problem (error ${status}).`;
  return msg ?? `The server said no (error ${status}).`;
}
