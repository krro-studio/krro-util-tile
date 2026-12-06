package top.kzre.krro.util.tile;

import top.kzre.krro.util.math.KMath;
import top.kzre.krro.util.pool.*;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class CanvasUtils {
    private static final float EPSILON = 1e-6f;


    private CanvasUtils() {}

    /**
     * aabb 包围盒转 脏瓦片
     */
    public static Set<Long> aabbTiles(int tileSize,
                                      double minX, double minY,
                                      double maxX, double maxY) {
        Set<Long> result = new HashSet<>();
        if (minX > maxX || minY > maxY) return result;
        float eps = 1e-6f;
        int minTx = (int) Math.floor((minX - eps) / tileSize);
        int maxTx = (int) Math.floor((maxX + eps) / tileSize);
        int minTy = (int) Math.floor((minY - eps) / tileSize);
        int maxTy = (int) Math.floor((maxY + eps) / tileSize);
        for (int ty = minTy; ty <= maxTy; ty++) {
            for (int tx = minTx; tx <= maxTx; tx++) {
                result.add(TiledCanvas.t(tx, ty));
            }
        }
        return result;
    }

    public static Set<Long> canvasTiles(int tileSize, int canvasW, int canvasH) {
        Set<Long> tiles = new HashSet<>();
        int minTx = TiledCanvas.tile(0, tileSize);
        int maxTx = TiledCanvas.tile(canvasW - 1, tileSize);
        int minTy = TiledCanvas.tile(0, tileSize);
        int maxTy = TiledCanvas.tile(canvasH - 1, tileSize);
        for (int ty = minTy; ty <= maxTy; ty++) {
            for (int tx = minTx; tx <= maxTx; tx++) {
                tiles.add(TiledCanvas.t(tx, ty));
            }
        }
        return tiles;
    }

    /**
     * 对 Canvas 进行双线性插值采样，结果存入 out。
     * 临时数组可复用，避免重复分配。
     */
    @Deprecated
    public static void bilinearSample(Canvas src, float x, float y, float[] out,
                                      float[] s00, float[] s10, float[] s01, float[] s11) {
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int x1 = x0 + 1;
        int y1 = y0 + 1;
        float fx = x - x0;
        float fy = y - y0;

        src.getPixel(x0, y0, s00);
        src.getPixel(x1, y0, s10);
        src.getPixel(x0, y1, s01);
        src.getPixel(x1, y1, s11);

        int c = src.getChannels();
        for (int i = 0; i < c; i++) {
            float top = s00[i] + (s10[i] - s00[i]) * fx;
            float bot = s01[i] + (s11[i] - s01[i]) * fx;
            out[i] = top + (bot - top) * fy;
        }
    }

    @Deprecated
    public static void bilinearSample(
            Canvas src,
            float x, float y,float[] out) {
        int channels = src.getChannels();
        FloatsHolder holder = PoolManagers.floats().getHolder();
        FloatsPool pool = holder.getPool(channels);
        float[] sample00 = pool.acquire();
        float[] sample10 = pool.acquire();
        float[] sample01 = pool.acquire();
        float[] sample11 = pool.acquire();
        try{
            bilinearSample(src, x, y, out, sample00, sample10, sample01, sample11);
        }finally {
            pool.release(sample00);
            pool.release(sample10);
            pool.release(sample01);
            pool.release(sample11);
        }
    }

    /**
     * 仅保留与给定矩形区域相交的瓦片。
     *
     * @param tiles    原始瓦片键集合
     * @param tileSize 瓦片边长（像素）
     * @param x        裁剪区域左上角 x 坐标（含）
     * @param y        裁剪区域左上角 y 坐标（含）
     * @param width    裁剪区域宽度
     * @param height   裁剪区域高度
     * @return 裁剪后的瓦片集合
     */
    public static Set<Long> clipTiles(Set<Long> tiles, int tileSize,
                                      float x, float y, float width, float height) {
        return clipTilesAABB(tiles, tileSize, x, y, x + width, y + height);
    }

    /**
     * 仅保留与 (0,0) 为起点、宽高为 width×height 的矩形相交的瓦片。
     */
    public static Set<Long> clipTiles(Set<Long> tiles, int tileSize,
                                      float width, float height) {
        return clipTilesAABB(tiles, tileSize, 0f, 0f, width, height);
    }

    public static Set<Long> clipTilesAABB(Set<Long> tiles, int tileSize,
                                          float minX, float minY, float maxX, float maxY) {
        if(tiles == null){
            return  null;
        }
        if (tiles.isEmpty()) {
            return new HashSet<>();
        }
        Set<Long> result = new HashSet<>();
        for (Long key : tiles) {
            int tx = TiledCanvas.unpackTx(key);
            int ty = TiledCanvas.unpackTy(key);
            float tileLeft = (float) tx * tileSize;
            float tileRight = tileLeft + tileSize;
            float tileTop = (float) ty * tileSize;
            float tileBottom = tileTop + tileSize;

            // 检查矩形是否有交集（不包含仅边界相切的情况）
            if (tileLeft < maxX && tileRight > minX &&
                    tileTop < maxY && tileBottom > minY) {
                result.add(key);
            }
        }
        return result;
    }

    public static Set<Long> transformTile(
            Long tileKey,
            int tileSize,
            float[] mat2d) {
        return transformTiles(Collections.singleton(tileKey), tileSize, mat2d);
    }

    public static Set<Long> transformTiles(
            Set<Long> localDirtyTiles,
            int tileSize,
            float[] mat2d) {

        if (localDirtyTiles == null || mat2d == null || mat2d.length < 6) {
            return null;
        }
        if (localDirtyTiles.isEmpty()) {
            return new HashSet<>();
        }

        Set<Long> result = new HashSet<>();
        for (Long tileKey : localDirtyTiles) {
            int localTX = TiledCanvas.unpackTx(tileKey);
            int localTY = TiledCanvas.unpackTy(tileKey);

            float x1 = localTX * tileSize;
            float y1 = localTY * tileSize;
            float x2 = x1 + tileSize;
            float y2 = y1 + tileSize;

            float[] p00 = KMath.mat2dTransformPoint(mat2d, x1, y1);
            float[] p10 = KMath.mat2dTransformPoint(mat2d, x2, y1);
            float[] p01 = KMath.mat2dTransformPoint(mat2d, x1, y2);
            float[] p11 = KMath.mat2dTransformPoint(mat2d, x2, y2);
            float[][] quad = {p00, p10, p11, p01};

            // 计算 AABB（float精度）
            float minX = p00[0], maxX = p00[0], minY = p00[1], maxY = p00[1];
            for (float[] p : quad) {
                if (p[0] < minX) minX = p[0];
                if (p[0] > maxX) maxX = p[0];
                if (p[1] < minY) minY = p[1];
                if (p[1] > maxY) maxY = p[1];
            }

            int minWorldTX = (int) Math.floor((minX - EPSILON) / tileSize);
            int maxWorldTX = (int) Math.floor((maxX + EPSILON - 1e-12f) / tileSize);
            int minWorldTY = (int) Math.floor((minY - EPSILON) / tileSize);
            int maxWorldTY = (int) Math.floor((maxY + EPSILON - 1e-12f) / tileSize);

            for (int wy = minWorldTY; wy <= maxWorldTY; wy++) {
                for (int wx = minWorldTX; wx <= maxWorldTX; wx++) {
                    float rx = wx * tileSize;
                    float ry = wy * tileSize;
                    if (rectIntersectsQuad(rx, ry, tileSize, quad)) {
                        result.add(TiledCanvas.pack(wx, wy));
                    }
                }
            }
        }
        return result;
    }

    private static boolean pointInQuad(float px, float py, float[][] quad) {
        boolean positive = false, negative = false;
        for (int i = 0; i < 4; i++) {
            float[] a = quad[i];
            float[] b = quad[(i + 1) % 4];
            float cross = (b[0] - a[0]) * (py - a[1]) - (b[1] - a[1]) * (px - a[0]);
            if (cross > EPSILON) positive = true;
            else if (cross < -EPSILON) negative = true;
            if (positive && negative) return false;
        }
        return true;
    }

    private static boolean segmentsIntersect(float x1, float y1, float x2, float y2,
                                             float x3, float y3, float x4, float y4) {
        float d1 = direction(x3, y3, x4, y4, x1, y1);
        float d2 = direction(x3, y3, x4, y4, x2, y2);
        float d3 = direction(x1, y1, x2, y2, x3, y3);
        float d4 = direction(x1, y1, x2, y2, x4, y4);
        if (((d1 > EPSILON && d2 < -EPSILON) || (d1 < -EPSILON && d2 > EPSILON)) &&
                ((d3 > EPSILON && d4 < -EPSILON) || (d3 < -EPSILON && d4 > EPSILON))) {
            return true;
        }
        return false;
    }

    private static float direction(float x1, float y1, float x2, float y2, float x3, float y3) {
        return (x2 - x1) * (y3 - y1) - (y2 - y1) * (x3 - x1);
    }

    private static boolean rectIntersectsQuad(float rx, float ry, int tileSize, float[][] quad) {
        float rectLeft = rx;
        float rectRight = rx + tileSize;
        float rectTop = ry + tileSize;
        float rectBottom = ry;

        if (pointInQuad(rectLeft, rectBottom, quad) ||
                pointInQuad(rectLeft, rectTop, quad) ||
                pointInQuad(rectRight, rectBottom, quad) ||
                pointInQuad(rectRight, rectTop, quad)) {
            return true;
        }

        for (float[] p : quad) {
            if (p[0] >= rectLeft - EPSILON && p[0] <= rectRight + EPSILON &&
                    p[1] >= rectBottom - EPSILON && p[1] <= rectTop + EPSILON) {
                return true;
            }
        }

        for (int i = 0; i < 4; i++) {
            float[] a = quad[i];
            float[] b = quad[(i + 1) % 4];
            if (segmentsIntersect(a[0], a[1], b[0], b[1],
                    rectLeft, rectBottom, rectLeft, rectTop) ||
                    segmentsIntersect(a[0], a[1], b[0], b[1],
                            rectLeft, rectTop, rectRight, rectTop) ||
                    segmentsIntersect(a[0], a[1], b[0], b[1],
                            rectRight, rectTop, rectRight, rectBottom) ||
                    segmentsIntersect(a[0], a[1], b[0], b[1],
                            rectRight, rectBottom, rectLeft, rectBottom)) {
                return true;
            }
        }
        return false;
    }
}
