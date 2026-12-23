// Finding out that drawing went wrong without making drawing wait. Every answer about GL errors waits
// for the browser's GPU process, which at the start has megabytes of tiles to take in first.

/** Drawn frames after the start that are followed by a look for GL errors, then one in this many. */
const FIRST = 3, EVERY = 600, POLL_MS = 50;

interface Drawer {
  error(): string | undefined;
  /** Looks at what drawing does not wait to hear of; `error` then says. */
  check?(): void;
}

export interface TopoFaults {
  /** Call before drawing. */
  begin(g: WebGL2RenderingContext): void;
  /** Call after each part of a frame: whether the layer goes on. */
  fine(g: WebGL2RenderingContext, drew: boolean): boolean;
  /** Call after a whole frame that drew. */
  end(g: WebGL2RenderingContext): void;
}

/** `fail` ends the layer, and `signal` is aborted when it goes. */
export function topoFaults(topo: Drawer, fail: (reason: string) => void, repaint: () => void, signal: AbortSignal): TopoFaults {
  let frames = 0, looking = false;
  /** Frames still to be checked by themselves, after a look found an error that may be the map's own. */
  let suspect = 0;
  const failGl = (code: number) => fail(`WebGL error 0x${code.toString(16)} while drawing`);

  const look = (g: WebGL2RenderingContext) => {
    if (signal.aborted) return;
    topo.check?.();
    const error = topo.error(), code = g.getError();
    if (error) return fail(error);
    if (code === g.NO_ERROR || code === g.CONTEXT_LOST_WEBGL) return;
    // What did not fit is not drawn again to be found out.
    if (code === g.OUT_OF_MEMORY) return failGl(code);
    suspect = FIRST;
    repaint();
  };
  /** Look once the GPU process is through with what it has been told. */
  const lookLater = (g: WebGL2RenderingContext) => {
    looking = true;
    const done = g.fenceSync(g.SYNC_GPU_COMMANDS_COMPLETE, 0);
    const poll = () => {
      if (done && !signal.aborted && !g.isContextLost() && g.getSyncParameter(done, g.SYNC_STATUS) !== g.SIGNALED) return void setTimeout(poll, POLL_MS);
      g.deleteSync(done);
      looking = false;
      look(g);
    };
    setTimeout(poll, POLL_MS);
  };

  return {
    begin(g) {
      // Sets aside the map's own. A lost context may answer with the same error for ever.
      if (suspect) for (let i = 0; i < 16 && g.getError() !== g.NO_ERROR; i++);
    },
    fine(g, drew) {
      const error = topo.error();
      if (error) fail(error);
      else if (suspect && drew) {
        const code = g.getError();
        if (code !== g.NO_ERROR && code !== g.CONTEXT_LOST_WEBGL) failGl(code);
        else return true;
      } else return true;
      return false;
    },
    end(g) {
      if (suspect) suspect--;
      else if ((++frames <= FIRST || frames % EVERY === 0) && !looking) lookLater(g);
    },
  };
}
