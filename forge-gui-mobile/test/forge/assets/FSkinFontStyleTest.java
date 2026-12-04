package forge.assets;

import org.testng.Assert;
import org.testng.annotations.Test;

/** The arithmetic behind the bold and italic styles of FSkinFont, which needs no GL context. */
public class FSkinFontStyleTest {
    private static final float EPS = 0.0001f;

    @Test
    public void flagsMatchStyle() {
        Assert.assertFalse(FSkinFontStyle.REGULAR.isBold());
        Assert.assertFalse(FSkinFontStyle.REGULAR.isItalic());
        Assert.assertTrue(FSkinFontStyle.BOLD.isBold());
        Assert.assertFalse(FSkinFontStyle.BOLD.isItalic());
        Assert.assertFalse(FSkinFontStyle.ITALIC.isBold());
        Assert.assertTrue(FSkinFontStyle.ITALIC.isItalic());
        Assert.assertTrue(FSkinFontStyle.BOLD_ITALIC.isBold());
        Assert.assertTrue(FSkinFontStyle.BOLD_ITALIC.isItalic());
    }

    @Test
    public void ofCombinesFlags() {
        Assert.assertSame(FSkinFontStyle.of(false, false), FSkinFontStyle.REGULAR);
        Assert.assertSame(FSkinFontStyle.of(true, false), FSkinFontStyle.BOLD);
        Assert.assertSame(FSkinFontStyle.of(false, true), FSkinFontStyle.ITALIC);
        Assert.assertSame(FSkinFontStyle.of(true, true), FSkinFontStyle.BOLD_ITALIC);
    }

    @Test
    public void boldOffsetGrowsWithSizeButNeverVanishes() {
        Assert.assertEquals(FSkinFontStyle.boldOffset(8), 0.6f, EPS);
        Assert.assertEquals(FSkinFontStyle.boldOffset(40), 1.4f, EPS);
        Assert.assertTrue(FSkinFontStyle.boldOffset(60) > FSkinFontStyle.boldOffset(30));
    }

    @Test
    public void regularHasNoExtraWidth() {
        Assert.assertEquals(FSkinFontStyle.REGULAR.extraWidth(20, 10), 0f, EPS);
    }

    @Test
    public void extraWidthAddsBoldAndItalic() {
        final float bold = FSkinFontStyle.boldOffset(20);
        final float italic = FSkinFontStyle.ITALIC_SKEW * 10 / 2;
        Assert.assertEquals(FSkinFontStyle.BOLD.extraWidth(20, 10), bold, EPS);
        Assert.assertEquals(FSkinFontStyle.ITALIC.extraWidth(20, 10), italic, EPS);
        Assert.assertEquals(FSkinFontStyle.BOLD_ITALIC.extraWidth(20, 10), bold + italic, EPS);
    }

    @Test
    public void yRangeCoversAllCornersAndIgnoresOtherFloats() {
        //two quads, 4 corners of (x, y, color, u, v) each; the color is a huge float that must not count as y
        final float[] v = new float[40];
        final float[] ys = {10, 14, 14, 10, 12, 20, 20, 12};
        for (int i = 0; i < 8; i++) {
            v[i * 5] = i;
            v[i * 5 + 1] = ys[i];
            v[i * 5 + 2] = 1e9f;
        }
        final float[] range = {Float.MAX_VALUE, -Float.MAX_VALUE};
        FSkinFontStyle.accumulateYRange(v, 40, range);
        Assert.assertEquals(range[0], 10f, EPS);
        Assert.assertEquals(range[1], 20f, EPS);
    }

    @Test
    public void yRangeOfNothingStaysEmpty() {
        final float[] range = {Float.MAX_VALUE, -Float.MAX_VALUE};
        FSkinFontStyle.accumulateYRange(new float[20], 0, range);
        Assert.assertTrue(range[0] > range[1]);
    }

    @Test
    public void shearLeansTopRightAroundCenterWhenYPointsDown() {
        //a corner above the center (smaller y) moves right, below it moves left, on the center stays
        final float[] v = new float[15];
        v[0] = 5; v[1] = 0;  //top
        v[5] = 5; v[6] = 10; //center
        v[10] = 5; v[11] = 20; //bottom
        FSkinFontStyle.shearVertices(v, 15, 10, FSkinFontStyle.ITALIC_SKEW);
        Assert.assertEquals(v[0], 5 + 2f, EPS);
        Assert.assertEquals(v[5], 5f, EPS);
        Assert.assertEquals(v[10], 5 - 2f, EPS);
        //y, color and texture coordinates are not touched
        Assert.assertEquals(v[1], 0f, EPS);
        Assert.assertEquals(v[11], 20f, EPS);
    }

    @Test
    public void shearWithNegativeSkewLeansTopRightWhenYPointsUp() {
        final float[] v = new float[10];
        v[0] = 5; v[1] = 20; //top when y points up
        v[5] = 5; v[6] = 0;  //bottom
        FSkinFontStyle.shearVertices(v, 10, 10, -FSkinFontStyle.ITALIC_SKEW);
        Assert.assertEquals(v[0], 5 + 2f, EPS);
        Assert.assertEquals(v[5], 5 - 2f, EPS);
    }

    @Test
    public void shearOnlyTouchesTheGivenCount() {
        final float[] v = new float[10];
        v[0] = 5; v[1] = 0;
        v[5] = 5; v[6] = 0; //beyond the count: left alone
        FSkinFontStyle.shearVertices(v, 5, 10, FSkinFontStyle.ITALIC_SKEW);
        Assert.assertEquals(v[0], 7f, EPS);
        Assert.assertEquals(v[5], 5f, EPS);
    }
}
