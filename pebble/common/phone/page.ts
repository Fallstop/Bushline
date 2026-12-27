/**
 * Answers the settings page. It sends `{ op, ... }`, and gets `{ ok: answer }` or `{ sorry: words }`.
 * A plain Error is worded for the wearer. Any other kind is a fault of ours.
 */
export function answerPage(ops: { [op: string]: (message: any) => unknown }): void {
  Pebble.addEventListener('configmessage', (event) => {
    new Promise((resolve) => { resolve(ops[event.data.op](event.data)); }).then(
      (answer) => event.respond({ ok: answer === undefined ? null : answer }),
      (error) => {
        console.log('page', event.data.op, String(error));
        event.respond({ sorry: error.constructor === Error ? error.message : 'That did not work. Try again.' });
      },
    );
  });
}
