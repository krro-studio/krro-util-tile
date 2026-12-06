package top.kzre.krro.util.tile;

import java.util.Set;

public interface Canvas {
    int getTileSize();
    int getChannels();
    int getMinTileX();
    int getMaxTileX();
    int getMinTileY();
    int getMaxTileY();
    float[] getDefaultPixel();
    Tile getTile(int tx, int ty);

    Set<Long> getTiles();

    // ---------- 包内可见的瓦片访问 ----------
    Tile ensureTile(int tx, int ty);

    void deleteTiles(Iterable<Long> keys);

    int tileCount();

    // ---------- 公开的像素读写 ----------
    void getPixel(int x, int y, float[] out);


    void setPixel(int x, int y, float[] pixel);

    // ---------- 清空 ----------
    void clear();

    void getBounds(int[] out);

    SequentialIterator createSequentialIterator(int x, int y, int w, int h,
                                                boolean writable,
                                                ScanOrder order);

    SequentialIterator createSequentialIterator(int x, int y, int w, int h,
                                                boolean writable);

    RandomAccessIterator createRandomAccessIterator(boolean writable);

}
