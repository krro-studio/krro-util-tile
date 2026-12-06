package top.kzre.krro.util.tile;

import java.util.*;
import java.util.function.Consumer;

/**
 * 画布视图，基于瓦片坐标的矩形区域，实现 {@link Canvas} 接口。
 * 视图由一个起始瓦片索引 (minTx, minTy) 和瓦片数量 (tileW, tileH) 定义。
 * 所有读写操作均被限制在视图瓦片范围内，视图外的瓦片不可见且不会被修改。
 * 线程安全依赖于底层 {@link TiledCanvas}。
 */
final class CanvasView implements Canvas {
    private final Canvas canvas;
    private final int minTx;    // 视图左上角瓦片 X 索引（包含）
    private final int minTy;    // 视图左上角瓦片 Y 索引（包含）
    private final int tileW;    // 视图宽度（瓦片数）
    private final int tileH;    // 视图高度（瓦片数）

    CanvasView(Canvas  canvas, int minTx, int minTy, int tileW, int tileH) {
        if (tileW <= 0 || tileH <= 0) {
            throw new IllegalArgumentException("Tile width and height must be positive");
        }
        this.canvas = canvas;
        this.minTx = minTx;
        this.minTy = minTy;
        this.tileW = tileW;
        this.tileH = tileH;
    }

    // ───────── Canvas 接口实现 ─────────
    @Override
    public int getChannels() {
        return canvas.getChannels();
    }
    @Override
    public int getTileSize() {
        return canvas.getTileSize();
    }

    @Override
    public int getMinTileX() {
        return minTx;
    }

    @Override
    public int getMaxTileX() {
        return minTx + tileW - 1;
    }

    @Override
    public int getMinTileY() {
        return minTy;
    }

    @Override
    public int getMaxTileY() {
        return minTy + tileH - 1;
    }

    @Override
    public float[] getDefaultPixel() {
        return canvas.getDefaultPixel();
    }

    @Override
    public Tile getTile(int tx, int ty) {
        if (tx < minTx || tx > getMaxTileX() || ty < minTy || ty > getMaxTileY()) {
            return null;
        }
        return canvas.getTile(tx, ty);
    }

    @Override
    public Set<Long> getTiles() {
        Set<Long> keys = new HashSet<>();
        for (int ty = minTy; ty <= getMaxTileY(); ty++) {
            for (int tx = minTx; tx <= getMaxTileX(); tx++) {
                if (canvas.getTile(tx, ty) != null) {
                    keys.add(TiledCanvas.t(tx, ty));
                }
            }
        }
        return keys;
    }

    @Override
    public Tile ensureTile(int tx, int ty) {
        return canvas.ensureTile(tx, ty);
    }

    @Override
    public void deleteTiles(Iterable<Long> keys) {
        Iterator<Long> iterator = keys.iterator();
        List<Long> toRemove = tilesInBounds(iterator);
        canvas.deleteTiles(toRemove);
    }

    private List<Long> tilesInBounds(Iterator<Long> iterator) {
        int maxTx = getMaxTileX();
        int maxTy = getMaxTileY();
        List<Long> toRemove = new ArrayList<>();
        while (iterator.hasNext()) {
            Long key = iterator.next();
            int tx = TiledCanvas.unpackTx(key);
            int ty = TiledCanvas.unpackTy(key);
            if (canvas.getTile(tx, ty) == null ||
                    tx < minTx || tx > maxTx ||
                    ty < minTy || ty > maxTy) {
                continue;
            }
            toRemove.add(key);
        }
        return toRemove;
    }

    @Override
    public int tileCount() {
        int count = 0;
        for (int ty = minTy; ty <= getMaxTileY(); ty++) {
            for (int tx = minTx; tx <= getMaxTileX(); tx++) {
                if (canvas.getTile(tx, ty) != null) {
                    count++;
                }
            }
        }
        return count;
    }

    // ── 像素读写：将世界坐标转换为瓦片坐标，再委托给底层画布 ──
    @Override
    public void getPixel(int worldX, int worldY, float[] out) {
        int tileSize = getTileSize();
        int tx = TiledCanvas.tile(worldX, tileSize);
        int ty = TiledCanvas.tile(worldY, tileSize);
        if (tx < minTx || tx > getMaxTileX() || ty < minTy || ty > getMaxTileY()) {
            Arrays.fill(out, 0f);
            return;
        }
        canvas.getPixel(worldX, worldY, out);
    }



    // 通用数组版像素写入（带视图裁剪）
    @Override
    public void setPixel(int worldX, int worldY, float[] pixel) {
        int tileSize = getTileSize();
        int tx = TiledCanvas.tile(worldX, tileSize);
        int ty = TiledCanvas.tile(worldY, tileSize);
        if (tx < minTx || tx > getMaxTileX() || ty < minTy || ty > getMaxTileY()) {
            return;   // 视图外直接忽略
        }
        canvas.setPixel(worldX, worldY, pixel);
    }




    @Override
    public void clear() {
        Set<Long> tiles = getTiles();
    }

    @Override
    public void getBounds(int[] out) {
        if (out == null || out.length < 4)
            throw new IllegalArgumentException("out array must have length >= 4");
        out[0] = TiledCanvas.tileMin(minTx, getTileSize());
        out[1] = TiledCanvas.tileMin(minTy, getTileSize());
        out[2] = TiledCanvas.tileMax(getMaxTileX(), getTileSize());
        out[3] = TiledCanvas.tileMax(getMaxTileY(), getTileSize());
    }

    @Override
    public SequentialIterator createSequentialIterator(int worldX, int worldY,
                                                       int w, int h,
                                                       boolean writable, ScanOrder order) {
        int tileSize = getTileSize();
        int viewMinX = minTx * tileSize;
        int viewMinY = minTy * tileSize;
        int viewMaxX = (getMaxTileX() + 1) * tileSize;
        int viewMaxY = (getMaxTileY() + 1) * tileSize;

        int x0 = Math.max(worldX, viewMinX);
        int y0 = Math.max(worldY, viewMinY);
        int x1 = Math.min(worldX + w, viewMaxX);
        int y1 = Math.min(worldY + h, viewMaxY);
        if (x0 >= x1 || y0 >= y1) {
            return new EmptySequentialIterator();
        }
        return canvas.createSequentialIterator(x0, y0, x1 - x0, y1 - y0, writable, order);
    }

    @Override
    public SequentialIterator createSequentialIterator(int worldX, int worldY,
                                                       int w, int h,
                                                       boolean writable) {
        return createSequentialIterator(worldX, worldY, w, h, writable, ScanOrder.ROW_MAJOR);
    }

    @Override
    public RandomAccessIterator createRandomAccessIterator(boolean writable) {
        return new ViewRandomAccessIterator(writable);
    }



    // ───────── 视图感知的随机访问迭代器 ─────────
    private class ViewRandomAccessIterator implements RandomAccessIterator {
        private final RandomAccessIterator delegate;
        private final int minX, minY, maxX, maxY; // 视图像素范围

        ViewRandomAccessIterator(boolean writable) {
            int tileSize = getTileSize();
            this.minX = minTx * tileSize;
            this.minY = minTy * tileSize;
            this.maxX = (getMaxTileX() + 1) * tileSize - 1;
            this.maxY = (getMaxTileY() + 1) * tileSize - 1;
            this.delegate = canvas.createRandomAccessIterator(writable);
        }

        @Override
        public void moveTo(int x, int y) {
            delegate.moveTo(x, y);
        }

        @Override
        public void getPixel(float[] out) {
            int x = delegate.x();
            int y = delegate.y();
            if (x < minX || x > maxX || y < minY || y > maxY) {
                Arrays.fill(out, 0f);
                return;
            }
            delegate.getPixel(out);
        }

        @Override
        @Deprecated
        public void setPixel(float r, float g, float b, float a) {
            setPixel(new float[]{r, g, b, a});
        }

        // 通用数组版本，增加视图裁剪
        @Override
        public void setPixel(float[] pixel) {
            int x = delegate.x();
            int y = delegate.y();
            if (x < minX || x > maxX || y < minY || y > maxY) {
                return;   // 视图外忽略
            }
            delegate.setPixel(pixel);
        }

        @Override
        public int x() {
            return delegate.x();
        }

        @Override
        public int y() {
            return delegate.y();
        }

        @Override
        public boolean isWritable() {
            return delegate.isWritable();
        }
    }

    // 空顺序迭代器
    private static class EmptySequentialIterator implements SequentialIterator {

        @Override
        public boolean next() {
            return false;
        }

        @Override
        public void getPixel(float[] out) {

        }

        @Override
        public void setPixel(float r, float g, float b, float a) {

        }

        @Override
        public int x() {
            return 0;
        }

        @Override
        public int y() {
            return 0;
        }

        @Override
        public void reset() {

        }
    }
}