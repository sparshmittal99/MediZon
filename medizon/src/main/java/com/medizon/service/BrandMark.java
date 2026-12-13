package com.medizon.service;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;

/**
 * The MediZon brand mark: a lowercase m with a tilted ring around it, like Saturn's. The back of the ring passes
 * behind the m and the front crosses its legs, with a thin gap wherever one part goes over another.
 *
 * <p>Everything is worked out here, once, in a 64-unit box with the mark centred on (32, 32). The website's SVGs,
 * favicons, e-mail logo and Android drawables were generated from these shapes, and the invoice and prescription
 * PDFs draw them directly, so every copy of the logo is the same drawing.
 */
public final class BrandMark {

    private BrandMark() {}

    /** The three filled shapes, in drawing order: the back of the ring, then the m, then the front of the ring. */
    public record Parts(Area ringBack, Area m, Area ringFront) {}

    private static final Parts PARTS = build();

    /** How far the mark reaches from (32, 32), for fitting it into a circle or a tile. */
    public static final double REACH = reach(PARTS);

    public static Parts parts() {
        return new Parts((Area) PARTS.ringBack().clone(), (Area) PARTS.m().clone(), (Area) PARTS.ringFront().clone());
    }

    private static Parts build() {
        // The m: two arches on three equal legs, drawn in its own units and then placed at (32, 31), 0.76 times the size
        Path2D.Double m = new Path2D.Double();
        m.moveTo(12, 52);
        m.lineTo(12, 30);
        m.append(new Arc2D.Double(12, 20, 20, 20, 180, -180, Arc2D.OPEN), true);
        m.lineTo(32, 52);
        m.moveTo(32, 30);
        m.append(new Arc2D.Double(32, 20, 20, 20, 180, -180, Arc2D.OPEN), true);
        m.lineTo(52, 52);
        double s = 0.76, gap = 2.4;
        AffineTransform place = new AffineTransform();
        place.translate(32, 31);
        place.scale(s, s);
        place.translate(-32, -33);
        Area mShape = new Area(place.createTransformedShape(round(9.5).createStrokedShape(m)));
        Area mCut = new Area(place.createTransformedShape(round(9.5 + 2 * gap / s).createStrokedShape(m)));

        // The ring: an ellipse 60 wide and 17 high round (32, 32.5), tilted 16 degrees, lower on the left
        double rx = 30, ry = 8.5, cy = 32.5;
        AffineTransform tilt = AffineTransform.getRotateInstance(Math.toRadians(-16), 32, cy);
        Shape back = tilt.createTransformedShape(new Arc2D.Double(32 - rx, cy - ry, 2 * rx, 2 * ry, 180, -180, Arc2D.OPEN));
        Shape front = tilt.createTransformedShape(new Arc2D.Double(32 - rx, cy - ry, 2 * rx, 2 * ry, 0, -180, Arc2D.OPEN));
        Area frontGap = new Area(round(3.2 + 2 * gap).createStrokedShape(front));

        Area ringBack = new Area(round(2.4).createStrokedShape(back));
        ringBack.subtract(mCut);        // hidden where the m stands in front of it
        ringBack.subtract(frontGap);
        mShape.subtract(frontGap);      // the front of the ring crosses the legs
        Area ringFront = new Area(round(3.2).createStrokedShape(front));

        // Centre the whole mark on (32, 32)
        Area all = new Area(ringBack);
        all.add(mShape);
        all.add(ringFront);
        Rectangle2D b = all.getBounds2D();
        AffineTransform centre = AffineTransform.getTranslateInstance(32 - b.getCenterX(), 32 - b.getCenterY());
        ringBack.transform(centre);
        mShape.transform(centre);
        ringFront.transform(centre);
        return new Parts(ringBack, mShape, ringFront);
    }

    private static BasicStroke round(double width) {
        return new BasicStroke((float) width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    }

    private static double reach(Parts p) {
        double max = 0;
        double[] c = new double[6];
        for (Area a : new Area[] {p.ringBack(), p.m(), p.ringFront()}) {
            for (PathIterator it = a.getPathIterator(null, 0.05); !it.isDone(); it.next()) {
                if (it.currentSegment(c) != PathIterator.SEG_CLOSE) max = Math.max(max, Math.hypot(c[0] - 32, c[1] - 32));
            }
        }
        return max;
    }

    /**
     * Draws the mark centred on (cx, cy), sized so its farthest point is {@code radius} away from the centre.
     */
    public static void paint(Graphics2D g, double cx, double cy, double radius, Color mColour, Color ringColour) {
        double k = radius / REACH;
        AffineTransform at = new AffineTransform();
        at.translate(cx, cy);
        at.scale(k, k);
        at.translate(-32, -32);
        g.setColor(ringColour);
        g.fill(at.createTransformedShape(PARTS.ringBack()));
        g.setColor(mColour);
        g.fill(at.createTransformedShape(PARTS.m()));
        g.setColor(ringColour);
        g.fill(at.createTransformedShape(PARTS.ringFront()));
    }
}
