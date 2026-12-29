import { connect } from "node:net";

/** Does a program take connections on this port, at any of these addresses of this computer? */
export async function answers(port: number, hosts: string[]): Promise<boolean> {
  const one = (host: string) =>
    new Promise<boolean>((resolve) => {
      const s = connect({ port, host });
      const end = (yes: boolean) => {
        s.destroy();
        resolve(yes);
      };
      s.setTimeout(500, () => end(false));
      s.once("connect", () => end(true));
      s.once("error", () => end(false));
    });
  return (await Promise.all(hosts.map(one))).includes(true);
}
