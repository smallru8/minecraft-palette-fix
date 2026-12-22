# PaletteFix

適用於 **Minecraft 1.12.2 / Forge 14.23.5.x** 的小型 coremod，用來修正一個區塊儲存的 bug。在大型模組包裡，這個 bug 會讓放置方塊時發生崩潰，並且**清空子區塊的一部分**。

[English](README.md)

## 你需要這個模組嗎？

如果伺服器或用戶端的日誌裡出現類似下面的錯誤，就需要：

```
java.lang.IllegalArgumentException: The value 35313 is not in the specified inclusive range of 0 to 16383
    at org.apache.commons.lang3.Validate.inclusiveBetween(Validate.java:1032)
    at net.minecraft.util.BitArray.setAt(SourceFile:25)                          (func_188141_a)
    at net.minecraft.world.chunk.BlockStateContainer.set(BlockStateContainer.java:90)      (func_186014_b)
    at net.minecraft.world.chunk.BlockStateContainer.onResize(BlockStateContainer.java:75) (func_186008_a)
    at net.minecraft.world.chunk.BlockStatePaletteHashMap.idFor(SourceFile:28)   (func_186041_a)
    ...
```

數字會因模組包不同。範圍上限一定是 `2^n - 1`（8191、16383、32767……），而錯誤中的值比它大。

常見症狀：

- 有人在一個已經有**多種不同方塊**的區域**放置方塊**時發生錯誤（執行 `/setblock` 或機器放置方塊也一樣）。常見的地點是倉庫、機房、裝飾性建築，以及 AE2/RS 系統。
- 在伺服器上，這個例外通常會被記錄成 `Error executing task`，伺服器本身會繼續運作。放方塊的玩家常常會被斷線，因為他們的用戶端也碰到同一個 bug。
- 之後，**某個 16×16×16 子區塊的一部分會變成空氣**：從子區塊的某一層開始到頂端，全部消失。區塊存檔之後，損失就是永久的。
- 觸發過這個 bug 的子區塊，從磁碟載入時也可能讓遊戲崩潰。

只有在下面**兩個條件同時成立**時才會出現這個 bug：

1. 模組包註冊了夠多的方塊，讓方塊 ID 遠超過 1024（200 個以上模組的整合包很常見）
2. 單一個 16×16×16 子區塊裡有**超過 256 種不同的方塊狀態**。每一種方塊、顏色、方向和 metadata 值都算是一種獨立的狀態。

## 問題出在哪裡

每個 16×16×16 子區塊都透過*調色盤（palette）*來儲存方塊：

| 子區塊中不同狀態的數量 | 調色盤 | 每個方塊佔用的位元數 |
|---|---|---|
| 最多 16 種 | 線性（linear） | 4 |
| 最多 256 種 | 雜湊表（hash map） | 5–8 |
| 超過 256 種 | **全域**（直接存方塊狀態 ID） | 依註冊表計算 |

當子區塊超過 256 種狀態時，`BlockStateContainer.onResize` 會把它切換到全域調色盤。它會配置一個新的、全空（全部是空氣）的儲存陣列，再把每個方塊複製過去。這個新陣列的位元數是在 `BlockStateContainer.setBits` 裡計算的：

```java
this.bits = MathHelper.log2DeltaBruijn(Block.BLOCK_STATE_IDS.size());
```

`size()` 是已註冊方塊狀態的**數量**。但 Forge 分配狀態 ID 的方式是 `blockId << 4 | meta`，所以 ID 之間有大量空號，**最大的** ID 可能遠大於這個數量。舉例來說，大約 12,000 個已註冊狀態只需要 14 bit，但 ID 為 2207 的方塊，狀態 ID 是 35313，需要 16 bit。

複製迴圈一遇到第一個放不下的 ID，`BitArray.setAt` 就會拋出例外。這時子區塊已經指向新的陣列，迴圈還沒複製到的位置都還是 0，也就是空氣。這就是方塊消失的原因。

## PaletteFix 修正方式

PaletteFix 只修補 `BlockStateContainer.setBits` 裡的一個位元組碼指令。它把 `Block.BLOCK_STATE_IDS.size()` 的呼叫換成一個回傳 **65536** 的 hook：

```java
// 修改前
this.bits = MathHelper.log2DeltaBruijn(Block.BLOCK_STATE_IDS.size());               // 例如 14
// 修改後
this.bits = MathHelper.log2DeltaBruijn(PaletteFixHooks.globalPaletteSize(...));     // 16
```

- **為什麼是 16 bit：** Forge 1.12.2 把方塊 ID 限制在 0–4095、metadata 限制在 0–15，所以所有狀態 ID 都小於 65536。固定的位元數也確保伺服器和每個用戶端對區塊資料封包的格式看法一致。如果裝了擴充 ID 上限的模組、最大狀態 ID 更大，hook 會改回傳那個更大的值，所以位元數永遠不會低於實際需要。
- **代價：** 只有超過 256 種不同狀態的子區塊會改用 16 bit（原本是 13–14 bit）。
- **不依賴名稱：** 修補位置是靠指令序列找到的（`GETSTATIC Block.* : ObjectIntIdentityMap` → `INVOKEVIRTUAL ObjectIntIdentityMap.*()I` → `INVOKESTATIC MathHelper.*(I)I`），不依賴 SRG 或 MCP 名稱。原版的 `setBits(int)` 和 Forge 14.23.5.2860 的 `setBits(int, boolean)` 都適用。
- **失敗時保持安全：** 如果找不到這個指令序列（例如其他模組改寫了這個方法），類別會維持原樣不修改，並在日誌記錄一行 `ERROR ... The palette crash is NOT fixed`。

## 安裝

把 `palettefix-1.0.0.jar` 放進**伺服器和每個用戶端**的 `mods/` 資料夾。這個模組被標記為兩端都必須安裝，只有一邊有裝時，FML 會拒絕連線。

啟動時，日誌應該會出現：

```
[PaletteFix]: Patched net.minecraft.world.chunk.BlockStateContainer.setBits(IZ)V: ...
[PaletteFix]: [server started] BlockStateContainer.setBits is patched.
[PaletteFix]: [server started] Registered block states: 7785, highest state id: 40848. Global palette bits: vanilla 13, needed 16, PaletteFix 16. ...
```

如果 `needed` 大於 `vanilla`，代表你的模組包會受到這個 bug 影響。

## 重要注意事項

- **安裝之後不要移除這個模組。** 存檔格式沒有改變，但只要某個子區塊真的有超過 256 種狀態，在沒有 PaletteFix 的情況下載入那個區塊，就會再次觸發原本的 bug 並崩潰。重新安裝模組就能恢復一切。
- **這個模組不會找回已經遺失的方塊。** 請從備份還原受影響的 region 檔（`region/r.X.Z.mca`）。
