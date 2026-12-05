import { expect, type Locator, type Page } from "@playwright/test";
import { join } from "node:path";

const widths = [1440, 1280, 1024, 768, 390, 375];

export async function checkWorkspaceWidths(page: Page, name: string, keyControl: Locator, artifacts: string) {
  const original = page.viewportSize();
  if (!original) throw new Error("A fixed viewport is required for the responsive fixture");
  try {
    for (const width of widths) {
      await page.setViewportSize({ width, height: 900 });
      await expect(keyControl, name + " action at " + width).toBeVisible();
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth), {
        message: name + " must fit the page at " + width,
      }).toBeLessThanOrEqual(width);
      const control = await keyControl.boundingBox();
      expect(control?.x).toBeGreaterThanOrEqual(0);
      expect(control ? control.x + control.width : undefined).toBeLessThanOrEqual(width + 1);
      const dialog = page.getByRole("dialog");
      if (await dialog.isVisible()) {
        const bounds = await dialog.boundingBox();
        expect(bounds).not.toBeNull();
        if (!bounds) throw new Error("The open dialog must have a bounding box");
        expect(bounds.x).toBeGreaterThanOrEqual(0);
        expect(bounds.x + bounds.width).toBeLessThanOrEqual(width);
        expect(bounds.y).toBeGreaterThanOrEqual(0);
        expect(bounds.y + bounds.height).toBeLessThanOrEqual(900);
      }
      await page.screenshot({ path: join(artifacts, "m210-" + name + "-" + width + ".png"), fullPage: true });
    }
  } finally {
    await page.setViewportSize(original);
  }
}
