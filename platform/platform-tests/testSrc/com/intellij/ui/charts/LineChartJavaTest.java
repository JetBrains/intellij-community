package com.intellij.ui.charts;

import com.intellij.util.Consumer;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

public class LineChartJavaTest {

  @Test
  public void createCategoryDatasetTest() {
    CategoryLineDataset<Double> dataset = LineDataset.of(-1.0, 0.0, 1.0, 2.0, 3.0);

    Iterable<Coordinates<Integer, Double>> data = dataset.getData();
    Iterator<Coordinates<Integer, Double>> iterator = data.iterator();

    assertInstanceOf(ArrayList.class, data);
    assertEquals(Coordinates.of(0, -1.0), iterator.next());
    assertEquals(Coordinates.of(1, 0.0), iterator.next());
    assertEquals(Coordinates.of(2, 1.0), iterator.next());
    assertEquals(Coordinates.of(3, 2.0), iterator.next());
    assertEquals(Coordinates.of(4, 3.0), iterator.next());
    assertFalse(iterator.hasNext());
  }

  @Test
  public void createXYDatasetTest() {
    Integer[] xs = {-1, 0, 1};
    Double[] ys = {-100.0, 0.0, 100.0};
    XYLineDataset<Integer, Double> dataset = LineDataset.of(xs, ys);

    Iterable<Coordinates<Integer, Double>> data = dataset.getData();
    Iterator<Coordinates<Integer, Double>> iterator = data.iterator();

    assertInstanceOf(ArrayList.class, data);
    assertEquals(Coordinates.of(-1, -100.0), iterator.next());
    assertEquals(Coordinates.of(0, 0.0), iterator.next());
    assertEquals(Coordinates.of(1, 100.0), iterator.next());
    assertFalse(iterator.hasNext());
  }

  @Test
  public void fastCreateLineChartTest() {
    CategoryLineChart<Double> chart = LineChart.of(1.0, 2.0, 3.0, 4.0, 5.0);
    CategoryLineDataset<Double> negativeValues = LineDataset.of(-1.0, -2.0, -3.0, -4.0, -5.0);
    chart.getDatasets().add(negativeValues);
    MinMax<Integer, Double> xy = chart.findMinMax();

    assertEquals(2, chart.getDatasets().size());
    assertInstanceOf(JComponent.class, chart.getComponent());

    assertEquals(Integer.valueOf(0), xy.xMin);
    assertEquals(Integer.valueOf(4), xy.xMax);
    assertEquals(Double.valueOf(-5.0), xy.yMin);
    assertEquals(Double.valueOf(5.0), xy.yMax);
  }

  @Test
  public void gridLineChartTest() {
    Double[] doubles = {1.0, 2.0, 3.0, 4.0, 5.0};
    CategoryLineChart<Double> chart = LineChart.of(doubles);
    AtomicInteger counter = new AtomicInteger();

    final Consumer<GridLine<Integer, Double, ?>> common = gridline -> {
      MinMax<Integer, Double> xy = gridline.getXY();
      assertEquals(Integer.valueOf(0), xy.xMin);
      assertEquals(Integer.valueOf(4), xy.xMax);
      assertEquals(Double.valueOf(1.0), xy.yMin);
      assertEquals(Double.valueOf(5.0), xy.yMax);

      // mutations:
      xy.setXMin(-1);
      xy.setXMax(60000);
      xy.setYMin(-1.0);
      xy.setYMax(-60000.0);

      assertEquals(doubles[counter.getAndIncrement()], gridline.getValue());
    };

    chart.getGrid().setXPainter(gridline -> {
      assertEquals(Integer.valueOf(counter.getAndIncrement()), gridline.getValue());
      common.consume(gridline);
    });
    counter.set(0);
    chart.getGrid().setYPainter(gridline -> {
      assertEquals(doubles[counter.getAndIncrement()], gridline.getValue());
      common.consume(gridline);
    });
  }

  @Test
  public void dynamicUpdateTest() {
    XYLineDataset<Double, Double> maxValuesDataset = new XYLineDataset<>();
    maxValuesDataset.setLabel("MAX VALUES");

    XYLineDataset<Double, Double> minValuesDataset = new XYLineDataset<>();
    minValuesDataset.setLabel("MIN VALUES");

    XYLineChart<Double, Double> chart = LineChart.of(maxValuesDataset, minValuesDataset);

    assertFalse(chart.getDataset("MAX VALUES").getData().iterator().hasNext());
    assertFalse(chart.getDataset("MIN VALUES").getData().iterator().hasNext());

    for (int i = 1; i < 1000; i++) {
      chart.getDataset("MAX VALUES").add(Coordinates.of( Double.valueOf(i), Double.valueOf(i)));
      assertEquals(i, ((List<?>) chart.getDataset("MAX VALUES").getData()).size());
      assertFalse(chart.getDataset("MIN VALUES").getData().iterator().hasNext());
    }
  }

  @Test
  public void customGeneratorDataset() {
    XYLineChart<Integer, Double> chart = LineChart.of(new XYLineDataset<>());
    ChartUtils.generator(45).prepare(-360, 360).forEach(value -> {
      chart.getDataset().add(Coordinates.of(value, Math.sin(Math.toRadians(value))));
    });

    MinMax<Integer, Double> xy = chart.findMinMax();
    assertEquals(Integer.valueOf(-360), xy.xMin);
    assertEquals(Integer.valueOf(360), xy.xMax);

    Iterator<Coordinates<Integer, Double>> iterator = chart.getDataset().getData().iterator();
    for (int i = -360; i <= 360; i += 45) {
      Coordinates<Integer, Double> next = iterator.next();
      assertEquals(Integer.valueOf(i), next.getX());
      assertEquals(Double.valueOf(Math.sin(Math.toRadians(i))), next.getY());
    }
    assertFalse(iterator.hasNext());
  }
}
