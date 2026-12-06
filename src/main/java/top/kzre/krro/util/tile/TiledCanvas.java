package top.kzre.krro.util.tile;

import lombok.Getter;
import top.kzre.krro.util.pool.FloatsHolder;
import top.kzre.krro.util.pool.FloatsPool;
import top.kzre.krro.util.pool.PoolManagers;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 瓦片画布 —— 高性能 RGBA float 图像存储，支持负索引和动态扩展。
 * <p>
 * 画布级别的访问是线程安全的，如增删瓦片。
 * 但瓦片数据的读写不是线程安全的。
 * <p>
 */
public final class TiledCanvas implements Canvas, AutoCloseable {

    // 内部锁
    private final Object lock = new Object();

    @Deprecated
    public static long pack(int tx, int ty) {
        return ((long) tx << 32) | (ty & 0xFFFFFFFFL);
    }

    public static int tileMin(int tile, int tileSize){
        return tile * tileSize;
    }

    public static int tileMax (int tile, int tileSize){
        return (tile + 1) * tileSize - 1;
    }

    private static final LongObjectMap<Long> tileKeyMap = new LongObjectMap<>();

    public static Long t(int tx, int ty) {
        long k = ((long) tx << 32) | (ty & 0xFFFFFFFFL);
        Long cached = tileKeyMap.get(k);
        if (cached != null) {
            return cached;
        }
        Long boxed = k;
        Long existing = tileKeyMap.putIfAbsent(k, boxed);
        return existing != null ? existing : boxed;
    }

    public static int unpackTx(long key) {
        return (int) (key >> 32);
    }

    public static int unpackTy(long key) {
        return (int) key;
    }

    public static int tile(int worldCoord, int tileSize) {
        return Math.floorDiv(worldCoord, tileSize);
    }

    public static int local(int worldCoord, int tileSize) {
        return Math.floorMod(worldCoord, tileSize);
    }

    public static int localOffset(int worldX, int worldY, int tileSize, int channels) {
        int localX = local(worldY, tileSize);
        int localY = local(worldX, tileSize);

        return offset(localX, localY, tileSize, channels);
    }

    public static int offset(int localX, int localY, int tileSize, int channels) {
        return (localY * tileSize + localX) * channels;
    }

    @Deprecated
    public static int tileX(int worldX, int tileSize) {
        return Math.floorDiv(worldX, tileSize);
    }

    @Deprecated
    public static int tileY(int worldY, int tileSize) {
        return Math.floorDiv(worldY, tileSize);
    }

    @Deprecated
    public static int localX(int worldX, int tileSize) {
        return Math.floorMod(worldX, tileSize);
    }

    @Deprecated
    public static int localY(int worldY, int tileSize) {
        return Math.floorMod(worldY, tileSize);
    }

    private static final FloatsHolder holder;
    static {
        holder = PoolManagers.floats().getHolder();
    }

    // ---------- 字段 ----------
    @Getter
    private final int tileSize;
    @Getter
    private final int channels;          // 实例变量，final，默认 4
    private final ConcurrentHashMap<Long, Tile> tiles;

    // 特殊暴露，外部不该直接修改
    @Getter
    private final float[] defaultPixel;
    private final int lengthPerTile;
    private final int pixelPerTile;
    // ---------- 范围查询 ----------
    @Getter
    private volatile int minTileX;
    @Getter
    private volatile int maxTileX;
    @Getter
    private volatile int minTileY;
    @Getter
    private volatile int maxTileY;
    @Getter
    private volatile boolean readonly = false;

    @Getter
    private volatile boolean closed = false;

    private final TileFactory tileFactory;
    private final TiledCanvasCleaner.Registration registration;

    // ---------- 构造器 ----------

    @Deprecated
    public TiledCanvas(int tileSize) {
        this(tileSize, new float[]{0f, 0f, 0f, 0f}, DefaultTileFactory.INSTANCE);
    }

    public TiledCanvas(int tileSize, float[] defaultPixel) {
        this(tileSize, defaultPixel, DefaultTileFactory.INSTANCE);
    }

    /**
     * 完整构造器。
     *
     * <p><b>通道数从 defaultPixel 推导</b>：{@code channels = defaultPixel.length}。
     * 不再单独传 channels——避免和 defaultPixel 长度不一致。
     *
     * @param tileSize     瓦片边长，必须 &gt; 0
     * @param defaultPixel 默认像素值。数组长度即通道数
     * @param tileFactory  瓦片工厂
     */
    public TiledCanvas(int tileSize, float[] defaultPixel, TileFactory tileFactory) {
        if (tileSize <= 0) {
            throw new IllegalArgumentException("tileSize must be positive");
        }
        if (defaultPixel == null || defaultPixel.length == 0) {
            throw new IllegalArgumentException("defaultPixel must not be null or empty");
        }
        if (tileFactory == null) {
            throw new IllegalArgumentException("tileFactory must not be null");
        }

        this.tileFactory  = tileFactory;
        this.tileSize     = tileSize;
        this.channels     = defaultPixel.length;
        this.tiles        = new ConcurrentHashMap<>();
        this.registration = TiledCanvasCleaner.register(this, this.tiles);
        this.defaultPixel = defaultPixel.clone();
        this.minTileX     = Integer.MAX_VALUE;
        this.maxTileX     = Integer.MIN_VALUE;
        this.minTileY     = Integer.MAX_VALUE;
        this.maxTileY     = Integer.MIN_VALUE;
        pixelPerTile = tileSize * tileSize;
        lengthPerTile = pixelPerTile * channels;
    }


    @Override
    public Tile getTile(int tx, int ty) {
        return tiles.get(pack(tx, ty));
    }

    public Tile getTile(Long key) {
        return tiles.get(key);
    }

    public Tile getTile(long key) {
        return tiles.get(key);
    }


    @Override
    public Set<Long> getTiles() {
        return tiles.keySet();
    }

    public TiledCanvas setReadonly(boolean readonly) {
        this.readonly = readonly;
        return this;
    }



    // ---------- 包内可见的瓦片访问 ----------
    @Override
    public Tile ensureTile(int tx, int ty) {
        checkWritable();

        Long key = t(tx, ty);
        Tile tile = tiles.get(key);

        // 快速路径
        if (tile != null) {
            return tile;
        }

        float[] raw = allocateTile();
        fillDefaultPixel(raw);
        HeapTileData data = new HeapTileData(raw);
        Tile newTile = createTile(tx, ty, data);
        Tile existing = tiles.putIfAbsent(key, newTile);
        if (existing != null) {
            data.release();
            return existing;
        }
        synchronized (lock) {
            updateExtent(tx, ty);
        }
        return newTile;
    }

    public Tile ensureTile(Long key){
        return ensureTile(unpackTx(key), unpackTy(key));
    }

    public TiledCanvas ensureTiles(Set<Long> keys) {
        keys.forEach(this::ensureTile);
        return this;
    }

    public void deleteTile(int tx, int ty) {
        checkWritable();

        long key = pack(tx, ty);
        Tile removed = tiles.remove(key);
        if (removed != null) {
            removed.getDataRef().release();
            synchronized (lock) {
                recomputeExtent();
            }
        }
    }

    public void deleteTile(Long key){
        checkWritable();

        Tile removed = tiles.remove(key);
        if (removed != null) {
            removed.getDataRef().release();
            synchronized (lock) {
                recomputeExtent();
            }
        }
    }

    @Override
    public void deleteTiles(Iterable<Long> keys){
        checkWritable();

        if(keys == null) {
            return;
        }
        for (Long key : keys) {
            Tile removed = tiles.remove(key);
            if (removed != null) {
                removed.getDataRef().release();
            }
        }
    }

    public void replaceTile(int tx, int ty, ByteBuffer buffer) {
        DirectTileData directTileData = new DirectTileData(buffer, lengthPerTile);
        replaceTileOwned(tx, ty, directTileData);
    }


    public void replaceTile(Tile tile) {
        if (tile == null) throw new IllegalArgumentException("tile cannot be null");
        TileData dataRef = tile.getDataRef();
        replaceTileShared(tile.tx(), tile.ty(), dataRef);
    }

    public void replaceTile(int tx, int ty, Supplier<TileData> factory) {
        TileData tileData = factory.get();
        replaceTileOwned(tx, ty, tileData);
    }

    private void replaceTileShared(int tx, int ty, TileData tileData) {
        if (tileData == null) throw new IllegalArgumentException("tileData cannot be null");
        if(!tileData.valid()) throw  new IllegalArgumentException("tileData is released");
        checkWritable();

        long tileKey = pack(tx, ty);
        synchronized (lock) {
            Tile oldTile = this.tiles.get(tileKey);
            if (oldTile != null) {
                oldTile.replaceData(tileData);
            }else {
                // 外部提供的数据，提升引用计数
                tileData.acquire();
                Tile tile = createTile(tx, ty, tileData);
                this.tiles.put(tileKey, tile);
            }
        }
    }

    private Tile createTile(int tx, int ty, TileData tileData) {
        Tile tile = tileFactory.create(tx, ty, tileData);
        tile.attach(this);
        return tile;
    }

    private void replaceTileOwned(int tx, int ty, TileData tileData) {
        if (tileData == null) throw new IllegalArgumentException("tileData cannot be null");
        checkWritable();
        long tileKey = pack(tx, ty);
        synchronized (lock) {
            Tile oldTile = this.tiles.get(tileKey);
            if (oldTile != null) {
                oldTile.replaceDataOwned(tileData);
            } else {
                // 外部提供的数据内部创建的数据，获取初始的 1。
                Tile tile = createTile(tx, ty, tileData);
                this.tiles.put(tileKey, tile);
            }
        }
    }



    @Override
    public int tileCount() {
        return this.tiles.size();
    }

    // ---------- 公开的像素读写 ----------
    @Override
    public void getPixel(int x, int y, float[] out) {
        if (out == null || out.length < channels)
            throw new IllegalArgumentException("out array must have length >= 4");
        int tx = tile(x, tileSize);
        int ty = tile(y, tileSize);
        Tile tile = getTile(tx, ty);
        if (tile == null) {
            System.arraycopy(defaultPixel, 0, out, 0, channels);
            return;
        }
        int lx = local(x, tileSize);
        int ly = local(y, tileSize);
        tile.getPixel(lx, ly, out, tileSize, channels);
    }




    @Override
    public void setPixel(int x, int y, float[] pixel) {
        checkWritable();

        if (pixel.length < channels) throw new IllegalArgumentException("pixel array too short");
        int tx = tile(x, tileSize);
        int ty = tile(y, tileSize);
        Tile tile = ensureTile(tx, ty);
        int lx = local(x, tileSize);
        int ly = local(y, tileSize);
        tile.setPixel(lx, ly, pixel, tileSize, channels);   // tile.setPixel 也需支持数组
    }


    /**
     * 安全清空，如果是只读画布就不清空了。
     * 并且清空时候有错误也静默.
     */
    @Deprecated
    public void safeClear(){
        try{
            clear();
        }catch (Throwable ignored){
        }
    }

    // ---------- 清空 ----------
    @Override
    public void clear() {
        checkWritable();

        if (tiles == null || tiles.isEmpty()) return;

        for (Map.Entry<Long, Tile> entry : tiles.entrySet()) {
            entry.getValue().getDataRef().release();
        }
        tiles.clear();
        synchronized (lock) {
            minTileX = Integer.MAX_VALUE;
            maxTileX = Integer.MIN_VALUE;
            minTileY = Integer.MAX_VALUE;
            maxTileY = Integer.MIN_VALUE;
        }
    }

    // COW 拷贝，不提供深拷贝
    public TiledCanvas copy(){
        TiledCanvas cloned = new TiledCanvas(tileSize, defaultPixel, DefaultTileFactory.INSTANCE);
        cloned.mergeCanvas(this);
        return cloned;
    }


    /**
     * 将另一个画布的数据共享到当前画布（引用计数增加，轻量级快照）。
     * 当前画布的原有数据会被释放。
     */
    @Deprecated
    public synchronized void shareFrom(TiledCanvas src) {
        mergeCanvas(src);
    }

    @Deprecated
    @Override
    public void getBounds(int[] out) {
        if (out == null || out.length < 4)
            throw new IllegalArgumentException("out array must have length >= 4");
        if (tiles.isEmpty()) {
            out[0] = out[1] = out[2] = out[3] = 0;
            return;
        }
        out[0] = tileMin(minTileX, tileSize);
        out[1] = tileMin(minTileY, tileSize);
        out[2] = tileMax(maxTileX, tileSize);
        out[3] = tileMax(maxTileY, tileSize);
    }


    @Override
    public SequentialIterator createSequentialIterator(
            int x, int y, int w, int h,
            boolean writable,
            ScanOrder order) {
        if (w <= 0 || h <= 0) throw new IllegalArgumentException("w and h must be positive");
        return new SeqIteratorImpl(this, x, y, w, h, writable, order);
    }

    @Override
    public SequentialIterator createSequentialIterator(
            int x, int y, int w, int h,
            boolean writable) {
        return createSequentialIterator(x, y, w, h, writable, ScanOrder.ROW_MAJOR);
    }

    /**
     * 创建随机访问迭代器。
     * @param writable 是否可写
     */
    @Override
    public RandomAccessIterator createRandomAccessIterator(boolean writable) {
        return new RandomAccessIteratorImpl(this, writable);
    }


    // ---------- 内部辅助 ----------
    private float[] allocateTile() {
        return holder.getPool(lengthPerTile).acquire();
    }

    private void fillDefaultPixel(float[] tile) {
        int len = tile.length;
        for (int i = 0; i < len; i += channels) {
            System.arraycopy(defaultPixel, 0, tile, i, defaultPixel.length);

        }
    }

    private void updateExtent(int tx, int ty) {
        if (tx < minTileX) minTileX = tx;
        if (tx > maxTileX) maxTileX = tx;
        if (ty < minTileY) minTileY = ty;
        if (ty > maxTileY) maxTileY = ty;
    }

    private void recomputeExtent() {
        if (tiles.isEmpty()) {
            minTileX = Integer.MAX_VALUE;
            maxTileX = Integer.MIN_VALUE;
            minTileY = Integer.MAX_VALUE;
            maxTileY = Integer.MIN_VALUE;
            return;
        }
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (Long key : tiles.keySet()) {
            int tx = unpackTx(key);
            int ty = unpackTy(key);
            if (tx < minX) minX = tx;
            if (tx > maxX) maxX = tx;
            if (ty < minY) minY = ty;
            if (ty > maxY) maxY = ty;
        }
        minTileX = minX;
        maxTileX = maxX;
        minTileY = minY;
        maxTileY = maxY;
    }



    /**
     * 合并瓦片数据（零拷贝）。
     * <p>
     * 直接使用传入的像素数组，<b>不进行复制</b>。调用者必须满足：
     * <ul>
     *   <li>数组长度必须为 {@code tileSize * tileSize * channels}</li>
     *   <li>数组必须是从 {@link top.kzre.krro.util.pool} 获取的，
     *       且调用者<b>转移所有权</b>给本画布，之后不得再修改或释放该数组</li>
     *   <li>若数组不符合池化要求（例如是普通 {@code new float[]}），
     *       将导致池污染和未定义行为，所有风险由调用者承担</li>
     * </ul>
     * <p>
     * 未出现在映射中的现有瓦片保持不变。若键已存在，则通过 {@link Tile#replaceData} 替换数据。
     *
     * @param newTiles 要合并的瓦片映射，键为 pack(tx, ty)，值为 RGBA float 数组（所有权转移）
     * @throws IllegalArgumentException 如果任意数组长度不匹配
     */
    @Deprecated
    public TiledCanvas mergeTiles(Map<Long, float[]> newTiles) {
        checkWritable();

        int expectedLen = tileSize * tileSize * channels;
        for (Map.Entry<Long, float[]> entry : newTiles.entrySet()) {
            long key = entry.getKey();
            float[] src = entry.getValue();

            if (src.length != expectedLen) {
                throw new IllegalArgumentException(
                        "Pixel array length mismatch: expected " + expectedLen + ", got " + src.length);
            }

            TileData newData = new HeapTileData(src);    // 直接使用外部数组，引用计数 = 1

            Tile existingTile = tiles.get(key);
            if (existingTile != null) {
                existingTile.replaceData(newData);   // 内部管理引用计数
            } else {
                Tile newTile = createTile(unpackTx(key), unpackTy(key), newData);
                tiles.put(key, newTile);
            }

            synchronized (lock) {
                updateExtent(unpackTx(key), unpackTy(key));
            }
        }
        return this;
    }

    /**
     * 将另一个画布的所有瓦片合并到当前画布中。
     * 已存在的瓦片会被替换，未存在的会被添加。源画布的数据通过引用计数共享，
     * 后续修改会在 COW 机制下自动分离。
     *
     * @param canvas 源画布，其 tileSize 必须与当前画布相同
     * @throws IllegalArgumentException 如果 tileSize 不匹配
     */
    public TiledCanvas mergeCanvas(TiledCanvas canvas) {
        checkWritable();

        if (canvas.tileSize != this.tileSize) {
            throw new IllegalArgumentException("tileSize mismatch");
        }

        for (Map.Entry<Long, Tile> entry : canvas.tiles.entrySet()) {
            long key = entry.getKey();
            Tile srcTile = entry.getValue();
            TileData srcData = srcTile.getDataRef();
            int tx = unpackTx(key);
            int ty = unpackTy(key);

            Tile existingTile = this.tiles.get(key);
            if (existingTile != null) {
                // 已存在：replaceData 内部 acquire 新数据、释放旧数据
                existingTile.replaceData(srcData);
            } else {
                // 不存在：外部 acquire 一次，代表当前画布持有
                srcData.acquire();
                this.tiles.put(key, createTile(tx, ty, srcData));
                synchronized (lock) {
                    updateExtent(tx, ty);
                }
            }
        }
        return this;
    }

    public void deleteTiles(Collection<Long> keys) {
        checkWritable();

        for (Long key : keys) {
            Tile removed = tiles.remove(key);
            if(removed != null) {
                removed.getDataRef().release();
            }
        }
    }

    /**
     * 版本化合并——把 {@code source} 中版本与本画布一致的瓦片数据并入。
     *
     * <p><b>语义</b>：逐瓦片比对版本，仅当本画布该位置的瓦片版本仍等于
     * {@code source} 对应瓦片的版本时，用 source 的 data 替换本画布的。
     * 版本不等的位置跳过——说明本画布该瓦片在快照之后被改过，source
     * 携带的是过期内容，不可覆盖。
     *
     * <p><b>版本判据</b>：由 {@link VersionedTile#version()} 提供。
     * COW 语义下引用相等即同一版本——任何写入都会替换 data 引用，
     * 导致版本前移，本方法对该瓦片放弃合并。不实现 {@link VersionedTile}
     * 的 data 退化为引用本身，只要实例不被换掉版本就不变。
     *
     * <p><b>方向性</b>：本画布是目标，{@code source} 是来源。source 携带
     * 的形态（例如带 GPU 装饰的瓦片）会覆盖本画布对应位置的现有形态。
     * 调用方需确保 source 是期望的权威形态——方向反了会丢失装饰。
     *
     * <p><b>所有权</b>：本方法不接管 {@code source}。成功的瓦片对 source
     * 的 data 做 acquire 一份给本画布；失败的位置不动。source 在方法返回
     * 后仍归调用方所有，其引用计数、生命周期不受本方法影响。
     *
     * <p><b>原子性</b>：逐瓦片粒度。某块瓦片版本不符只影响该位置，
     * 其余瓦片照常合并。返回值是实际合并的瓦片数，不做全有或全无保证——
     * 若需全有或全无语义，调用方自行编排。
     *
     * <p><b>前置条件</b>：本画布可写（{@link #checkWritable()} 通过）。
     *
     * <p><b>线程契约</b>：本画布的写入受内部同步保护；{@code source}
     * 在调用期间需对调用方独占——本方法只读 source，但并发修改 source
     * 会导致读到不一致的版本/数据对。
     *
     * @param source 来源画布，不得为 null
     * @return 实际合并的瓦片数；0 表示没有任何瓦片版本匹配
     * @throws IllegalArgumentException source 为 null
     * @throws IllegalStateException    本画布不可写
     */
    public int compareAndMerge(TiledCanvas source) {
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
        checkWritable();
        int merged = 0;
        for (Map.Entry<Long, Tile> e : source.tiles.entrySet()) {
            Tile dst = this.tiles.get(e.getKey());
            if (dst == null) continue;
            if (dst.compareAndReplaceData(e.getValue())) {
                merged++;
            }
        }
        return merged;
    }




    private void checkWritable() {
        if (closed) {
            throw new IllegalStateException("Canvas is closed");
        }
        if (readonly) {
            throw new UnsupportedOperationException("Canvas is read-only");
        }
    }

    /**
     * 只保留指定的瓦片，其余全部释放。
     *
     * <p>传入的 keys 里的瓦片保留（引用计数不变），不在集合里的瓦片
     * 释放并从画布移除。
     *
     * <p>若 keys 为 null 或空集，等同于清空整个画布。
     * 若 keys 里有不存在的瓦片键，静默忽略。
     *
     * @param keys 要保留的瓦片键集合（pack 后的 long）
     * @return this（链式）
     * @throws IllegalStateException    画布已关闭
     * @throws UnsupportedOperationException 画布只读
     */
    public TiledCanvas keepTiles(Set<Long> keys) {
        checkWritable();

        if (keys == null) {
            throw new IllegalArgumentException("keys must not be null");
        }

        if (keys.isEmpty()) {
            clear();
            return this;
        }

        // 先收集要删除的 key，避免边遍历边删
        // ConcurrentHashMap 的 keySet 迭代弱一致——安全但语义不清晰
        List<Long> toRemove = new ArrayList<>();
        for (Long key : tiles.keySet()) {
            if (!keys.contains(key)) {
                toRemove.add(key);
            }
        }

        for (Long key : toRemove) {
            Tile removed = tiles.remove(key);
            if (removed != null) {
                removed.getDataRef().release();
            }
        }

        // 有删除才重算 extent
        if (!toRemove.isEmpty()) {
            synchronized (lock) {
                recomputeExtent();
            }
        }

        return this;
    }

    public TiledCanvas keepTiles(Predicate<Tile> filter) {
        checkWritable();

        if (filter == null) {
            throw new IllegalArgumentException("filter must not be null");
        }

        // 先收集要删除的 key，避免边遍历边删
        // ConcurrentHashMap 的 keySet 迭代弱一致——安全但语义不清晰
        List<Long> toRemove = new ArrayList<>();
        for (Long key : tiles.keySet()) {
            Tile tile = tiles.get(key);
            if (!filter.test(tile)) {
                toRemove.add(key);
            }
        }

        for (Long key : toRemove) {
            Tile removed = tiles.remove(key);
            if (removed != null) {
                removed.getDataRef().release();
            }
        }

        // 有删除才重算 extent
        if (!toRemove.isEmpty()) {
            synchronized (lock) {
                recomputeExtent();
            }
        }

        return this;
    }

    public TiledCanvas keepAabb(double minX, double minY, double maxX, double maxY) {
        checkWritable();

        if (minX > maxX || minY > maxY) {
            clear();
            return this;
        }

        int minTx = tile((int) Math.floor(minX), tileSize);
        int maxTx = tile((int) Math.floor(maxX), tileSize);
        int minTy = tile((int) Math.floor(minY), tileSize);
        int maxTy = tile((int) Math.floor(maxY), tileSize);

        // 收集不在 AABB 范围内的 key
        List<Long> toRemove = new ArrayList<>();
        for (Long key : tiles.keySet()) {
            int tx = unpackTx(key);
            int ty = unpackTy(key);
            if (tx < minTx || tx > maxTx || ty < minTy || ty > maxTy) {
                toRemove.add(key);
            }
        }

        if (toRemove.isEmpty()) {
            return this; // 没有要删的，直接返回
        }

        for (Long key : toRemove) {
            Tile removed = tiles.remove(key);
            if (removed != null) {
                removed.getDataRef().release();
            }
        }

        synchronized (lock) {
            recomputeExtent();
        }

        return this;
    }

    @Override
    public void close() {
        if (closed) return;                        // 快速路径——无锁
        synchronized (lock) {
            if (closed) return;                    // 双检——幂等
            closed = true;                         // 先置标志——后续写操作立即拒绝

            // 释放所有瓦片数据（cleaner 线程走同一路径，由 done 保证只执行一次）
            registration.cleanup();

            // extent 重置（cleaner 不关心这个，只在主动 close 时需要）
            minTileX = Integer.MAX_VALUE;
            maxTileX = Integer.MIN_VALUE;
            minTileY = Integer.MAX_VALUE;
            maxTileY = Integer.MIN_VALUE;
        }
    }


    public void bilinearSample(float x, float y, float[] out,
                               float[] s00, float[] s10,
                               float[] s01, float[] s11) {
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int x1 = x0 + 1;
        int y1 = y0 + 1;
        float fx = x - x0;
        float fy = y - y0;

        this.getPixel(x0, y0, s00);
        this.getPixel(x1, y0, s10);
        this.getPixel(x0, y1, s01);
        this.getPixel(x1, y1, s11);

        for (int i = 0; i < channels; i++) {
            float top = s00[i] + (s10[i] - s00[i]) * fx;
            float bot = s01[i] + (s11[i] - s01[i]) * fx;
            out[i] = top + (bot - top) * fy;
        }
    }

    public void bilinearSample(float x, float y,float[] out) {
        FloatsPool pool = holder.getPool(channels);
        float[] sample00 = pool.acquire();
        float[] sample10 = pool.acquire();
        float[] sample01 = pool.acquire();
        float[] sample11 = pool.acquire();
        try{
            bilinearSample(x, y, out, sample00, sample10, sample01, sample11);
        }finally {
            pool.release(sample00);
            pool.release(sample10);
            pool.release(sample01);
            pool.release(sample11);
        }
    }

}