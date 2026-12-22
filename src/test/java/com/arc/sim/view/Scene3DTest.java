package com.arc.sim.view;

import com.arc.sim.CadModel;
import com.arc.sim.MeshRenderer;
import com.arc.sim.RocketGeometryExtractor;
import com.arc.sim.RocketPreviewPanel;
import com.arc.sim.SimRunner;
import com.arc.sim.lib.Designs;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class Scene3DTest {

    private static double area(CadModel.Flat f) {
        double s = 0;
        for (int t = 0; t < f.cls.length; t++) {
            int o = t * 9;
            double[] u = new double[3], v = new double[3];
            for (int k = 0; k < 3; k++) {
                u[k] = f.xyz[o + 3 + k] - f.xyz[o + k];
                v[k] = f.xyz[o + 6 + k] - f.xyz[o + k];
            }
            s += Math.sqrt(Math.pow(u[1] * v[2] - u[2] * v[1], 2) + Math.pow(u[2] * v[0] - u[0] * v[2], 2) + Math.pow(u[0] * v[1] - u[1] * v[0], 2)) / 2;
        }
        return s;
    }

    /** Every rocket comes out in metres, CAD or generated, and splitting long triangles keeps the surface. */
    @Test
    void rocketsAreInMetres() throws Exception {
        for (String id : new String[]{"MOD1E", "MOD3B"}) {
            SimRunner r = new SimRunner(Designs.extract(Designs.byId(id)));
            RocketGeometryExtractor.Geometry g = RocketGeometryExtractor.extract(r.getDocument().getRocket());
            CadModel.Flat f = Scene3D.rocketMetres(g);
            float hi = 0;
            for (int i = 0; i < f.xyz.length; i += 3) hi = Math.max(hi, f.xyz[i]);
            assertEquals(g.totalLength, hi, 0.03, id);
            CadModel.Flat s = Scene3D.split(f, g.totalLength / 36);
            assertEquals(area(f), area(s), 1e-3 * area(f));
            for (int t = 0; t < s.cls.length; t++) for (int k = 0; k < 3; k++)
                assertTrue(Math.abs(s.xyz[t * 9 + k * 3] - s.xyz[t * 9 + (k + 1) % 3 * 3]) <= g.totalLength / 36 + 1e-6);
            // The browser's viewer is told the same size.
            RocketPreviewPanel p = new RocketPreviewPanel();
            p.setGeometry(g, id);
            RocketPreviewPanel.WebScene w = p.webScene();
            float top = 0;
            for (int i = 0; i < w.xyz.length; i += 3) top = Math.max(top, w.xyz[i]);
            assertEquals(g.totalLength, top * w.toMetres, 0.03, id + " in the browser");
        }
    }

    /** Paint is read from the place on the surface under each pixel, depth keeps the near layer, see-through mixes. */
    @Test
    void paintDepthAndAlpha() {
        Shapes near = new Shapes(), far = new Shapes();
        near.quad(new double[]{0, -1, 1}, new double[]{2, -1, 1}, new double[]{2, 1, 1}, new double[]{0, 1, 1}, Float.NaN, 0);
        far.quad(new double[]{-2, -1, 0}, new double[]{2, -1, 0}, new double[]{2, 1, 0}, new double[]{-2, 1, 0}, Float.NaN, 0);
        MeshRenderer a = near.layer(new int[]{0xFF0000}, null), b = far.layer(new int[]{0x0000FF}, null);
        a.unlit = b.unlit = true;
        b.lut = new int[]{0x000000, 0x00FF00};
        b.paint = (x, y, z, t) -> x < -1 ? 0.1f : x < 0 ? 0.9f : Float.NaN;
        MeshRenderer.View v = new MeshRenderer.View();
        v.scale = 20;
        v.cx = 50;
        v.cy = 50;
        BufferedImage img = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
        MeshRenderer.Buffers buf = new MeshRenderer.Buffers();
        MeshRenderer.render(img, v, 0x101010, 1, buf, java.util.List.of(a, b));
        assertEquals(0xFF0000, img.getRGB(70, 50) & 0xFFFFFF, "near layer wins though drawn first");
        assertEquals(0x000000, img.getRGB(15, 50) & 0xFFFFFF);
        assertEquals(0x00FF00, img.getRGB(40, 50) & 0xFFFFFF);
        assertEquals(0x101010, img.getRGB(50, 5) & 0xFFFFFF);
        assertEquals(1, buf.depthAt(70, 50), 1e-6);
        double[] m = v.unproject(70, 50, 1);
        assertEquals(1, m[0], 1e-9);
        a.alpha = 0.5f;
        MeshRenderer.render(img, v, 0x101010, 1, buf, java.util.List.of(b, a));
        int mix = img.getRGB(70, 50) & 0xFFFFFF;
        assertTrue(Math.abs((mix >> 16) - 127) <= 1 && Math.abs((mix & 255) - 127) <= 1, Integer.toHexString(mix));
    }
}
