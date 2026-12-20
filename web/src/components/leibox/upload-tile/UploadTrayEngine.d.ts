export type UploadTile = {
  update(progress: number, color: string, animated: boolean): void
  leave(done: () => void): void
  destroy(): void
}
export function createUploadTile(canvas: HTMLCanvasElement): UploadTile | undefined
