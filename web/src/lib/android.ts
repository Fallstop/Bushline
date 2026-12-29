type Hints = { getHighEntropyValues(names: string[]): Promise<{ platformVersion?: string }> };
export type Device = { userAgent: string; userAgentData?: Hints };

const OLDEST = 13;

/** Whether this is an Android device new enough for the app (`minSdk`). */
export async function runsApp({ userAgent, userAgentData }: Device): Promise<boolean> {
  const version = /\bAndroid (\d+)/.exec(userAgent)?.[1];
  if (!version) return false;
  // Chromium says "Android 10" on every device and gives the true version only when asked.
  const hints = await userAgentData?.getHighEntropyValues(['platformVersion']).catch(() => undefined);
  return parseInt(hints?.platformVersion || version, 10) >= OLDEST;
}
