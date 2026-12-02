package forge.card;

import org.testng.Assert;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class CardFrameScaleTest {
    private static final float EPS = 0.0001f;

    @DataProvider(name = "scales")
    public Object[][] scales() {
        return new Object[][] {
                {0.1f, 1f}, {0.5f, 1f}, {1f, 1f},
                {1.05f, 1f},   // within the tolerance, not worth a bigger texture
                {1.06f, 2f}, {1.17f, 2f}, {1.5f, 2f}, {2f, 2f},
                {2.1f, 2f},
                {2.11f, 3f}, {3f, 3f},
                {10f, 3f}   // beyond the biggest tier the picture is stretched
        };
    }

    @Test(dataProvider = "scales")
    public void picksSmallestTierThatIsNotStretched(final float displayScale, final float expected) {
        Assert.assertEquals(CardFrameScale.refScale(displayScale), expected, EPS);
    }

    @Test
    public void bigEnoughTierIsNeverStretchedBeyondTolerance() {
        for (float scale = 0.05f; scale <= 3f; scale += 0.01f) {
            final float tier = CardFrameScale.refScale(scale);
            Assert.assertTrue(scale / tier <= CardFrameScale.STRETCH_TOLERANCE + EPS, "stretched at " + scale);
        }
    }

    @Test
    public void tierNeverDecreasesWithSize() {
        float previous = 0;
        for (float scale = 0.05f; scale <= 5f; scale += 0.01f) {
            final float tier = CardFrameScale.refScale(scale);
            Assert.assertTrue(tier >= previous, "went down at " + scale);
            previous = tier;
        }
    }

    @Test
    public void invalidSizesFallBackToReference() {
        Assert.assertEquals(CardFrameScale.refScale(0f), 1f, EPS);
        Assert.assertEquals(CardFrameScale.refScale(-2f), 1f, EPS);
        Assert.assertEquals(CardFrameScale.refScale(Float.NaN), 1f, EPS);
    }
}
