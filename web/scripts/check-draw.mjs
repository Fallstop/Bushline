import assert from 'node:assert/strict';

export async function checkDrawing({ page, click, btn, shot, mobile }) {
  await click('Library');
  await click('Offline maps');
  await click('Draw area');
  const estimate = btn('Check size');
  await estimate.waitFor();
  const corner = n => btn('Corner ' + n);
  const tap = (x,y) => mobile ? page.touchscreen.tap(x,y) : page.mouse.click(x,y);
  const [a,b,c,d] = mobile ? [[62,135],[315,506],[315,135],[62,506]] :
    [[487,115],[1090,628],[1090,115],[487,628]];
  for (const p of [a,b,c,d]) await tap(...p);
  await page.getByText(/Edges cross/).waitFor();
  assert.ok(await estimate.isDisabled());
  await page.waitForTimeout(280);
  await shot('crossed');
  await click('Clear');
  await click('Undo');
  await corner(4).waitFor();
  await click('Redo');
  assert.equal(await corner(1).count(),0);
  for (const p of [a,c,b,d]) await tap(...p);
  await click('Corner 2');
  await click('Insert after');
  await tap(...(mobile ? [152,300] : [690,346]));
  await corner(5).waitFor();
  assert.equal(await estimate.isDisabled(),false);
  const before = await corner(3).boundingBox();
  if (!mobile) {
    await page.mouse.move(before.x+23,before.y+23);
    await page.mouse.down();
    await page.mouse.move(before.x+90,before.y+65,{steps:10});
    await page.mouse.up();
    await page.waitForFunction(() => !document.querySelector('.drawing .save-plan')?.disabled);
    const after = await corner(3).boundingBox();
    assert.ok(after.x > before.x+60 && after.y > before.y+38);
    await click('Undo');
    const reset = await corner(3).boundingBox();
    assert.ok(Math.abs(reset.x-before.x) < 1);
  }
  await corner(3).focus();
  await page.keyboard.press('Shift+ArrowLeft');
  assert.ok((await corner(3).boundingBox()).x < before.x-9);
  await page.keyboard.press('Control+z');
  assert.ok(Math.abs((await corner(3).boundingBox()).x-before.x) < 1);
  await page.waitForTimeout(320);
  await shot('outline-edit');
  console.log('PASS crossed outline rejected, insert, nudge, drag undo, redo');
}
