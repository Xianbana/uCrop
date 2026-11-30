package com.yalantis.ucrop.task;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.exifinterface.media.ExifInterface;

import com.yalantis.ucrop.callback.BitmapCropCallback;
import com.yalantis.ucrop.model.CropParameters;
import com.yalantis.ucrop.model.ExifInfo;
import com.yalantis.ucrop.model.ImageState;
import com.yalantis.ucrop.util.BitmapLoadUtils;
import com.yalantis.ucrop.util.FileUtils;
import com.yalantis.ucrop.util.ImageHeaderParser;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;

/**
 * Crops part of image that fills the crop bounds.
 * <p/>
 * First image is downscaled if max size was set and if resulting image is larger that max size.
 * Then image is rotated accordingly.
 * Finally new Bitmap object is created and saved to file.
 */
public class BitmapCropTask extends AsyncTask<Void, Void, Throwable> {

    private static final String TAG = "BitmapCropTask";

    private static final String CONTENT_SCHEME = "content";

    private static final String READ_WRITE_AND_TRUNCATE = "rwt";

    private final WeakReference<Context> mContext;

    private Bitmap mViewBitmap;

    private final RectF mCropRect;
    private final RectF mCurrentImageRect;

    private float mCurrentScale, mCurrentAngle;
    private final int mMaxResultImageSizeX, mMaxResultImageSizeY;

    private final Bitmap.CompressFormat mCompressFormat;
    private final int mCompressQuality;
    private final String mImageInputPath, mImageOutputPath;
    private final Uri mImageInputUri, mImageOutputUri;
    private final ExifInfo mExifInfo;
    private final BitmapCropCallback mCropCallback;

    private int mCroppedImageWidth, mCroppedImageHeight;
    private int cropOffsetX, cropOffsetY;

    public BitmapCropTask(@NonNull Context context, @Nullable Bitmap viewBitmap, @NonNull ImageState imageState, @NonNull CropParameters cropParameters,
                          @Nullable BitmapCropCallback cropCallback) {

        mContext = new WeakReference<>(context);

        mViewBitmap = viewBitmap;
        RectF cropRect = imageState.getCropRect();
        RectF imageRect = imageState.getCurrentImageRect();
        mCropRect = cropRect == null ? new RectF() : new RectF(cropRect);
        mCurrentImageRect = imageRect == null ? new RectF() : new RectF(imageRect);

        mCurrentScale = imageState.getCurrentScale();
        mCurrentAngle = imageState.getCurrentAngle();
        mMaxResultImageSizeX = cropParameters.getMaxResultImageSizeX();
        mMaxResultImageSizeY = cropParameters.getMaxResultImageSizeY();

        mCompressFormat = cropParameters.getCompressFormat();
        mCompressQuality = cropParameters.getCompressQuality();

        mImageInputPath = cropParameters.getImageInputPath();
        mImageOutputPath = cropParameters.getImageOutputPath();
        mImageInputUri = cropParameters.getContentImageInputUri();
        mImageOutputUri = cropParameters.getContentImageOutputUri();
        mExifInfo = cropParameters.getExifInfo();

        mCropCallback = cropCallback;
    }

    @Override
    @Nullable
    protected Throwable doInBackground(Void... params) {
        if (mViewBitmap == null) {
            return new NullPointerException("ViewBitmap is null");
        } else if (mViewBitmap.isRecycled()) {
            return new NullPointerException("ViewBitmap is recycled");
        } else if (mCropRect.isEmpty() || mCurrentImageRect.isEmpty()
                || !(mCurrentScale > 0) || Float.isInfinite(mCurrentScale)) {
            return new IllegalArgumentException("Invalid crop bounds or scale");
        }

        if (mImageOutputUri == null) {
            return new NullPointerException("ImageOutputUri is null");
        }

        try {
            crop();
        } catch (Throwable throwable) {
            return throwable;
        } finally {
            mViewBitmap = null;
        }

        return null;
    }

    private void crop() throws IOException {
        Context context = mContext.get();
        if (context == null) throw new IOException("Crop context is unavailable");

        Bitmap original = mViewBitmap;
        Bitmap working = original;
        try {
            if (mMaxResultImageSizeX > 0 && mMaxResultImageSizeY > 0) {
                float cropWidth = mCropRect.width() / mCurrentScale;
                float cropHeight = mCropRect.height() / mCurrentScale;
                if (cropWidth > mMaxResultImageSizeX || cropHeight > mMaxResultImageSizeY) {
                    float scaleX = mMaxResultImageSizeX / cropWidth;
                    float scaleY = mMaxResultImageSizeY / cropHeight;
                    float resizeScale = Math.min(scaleX, scaleY);
                    working = Bitmap.createScaledBitmap(original,
                            Math.max(1, Math.round(original.getWidth() * resizeScale)),
                            Math.max(1, Math.round(original.getHeight() * resizeScale)), false);
                    mCurrentScale /= resizeScale;
                }
            }

            if (mCurrentAngle != 0) {
                Matrix matrix = new Matrix();
                matrix.setRotate(mCurrentAngle, working.getWidth() / 2, working.getHeight() / 2);
                Bitmap rotated = Bitmap.createBitmap(working, 0, 0, working.getWidth(), working.getHeight(), matrix, true);
                if (working != original && working != rotated) working.recycle();
                working = rotated;
            }

            cropOffsetX = Math.round((mCropRect.left - mCurrentImageRect.left) / mCurrentScale);
            cropOffsetY = Math.round((mCropRect.top - mCurrentImageRect.top) / mCurrentScale);
            mCroppedImageWidth = Math.round(mCropRect.width() / mCurrentScale);
            mCroppedImageHeight = Math.round(mCropRect.height() / mCurrentScale);

            if (shouldCrop(mCroppedImageWidth, mCroppedImageHeight)) {
                Bitmap cropped = Bitmap.createBitmap(working, cropOffsetX, cropOffsetY,
                        mCroppedImageWidth, mCroppedImageHeight);
                try { saveImage(context, cropped); }
                finally { if (cropped != working) cropped.recycle(); }
                if (mCompressFormat == Bitmap.CompressFormat.JPEG) copyExifForOutputFile(context);
            } else {
                FileUtils.copyFile(context, mImageInputUri, mImageOutputUri);
            }
        } finally {
            // The view can still draw the original while this task runs.
            if (working != original) working.recycle();
        }
    }

    private void copyExifForOutputFile(Context context) throws IOException {
        boolean hasImageInputUriContentSchema = BitmapLoadUtils.hasContentScheme(mImageInputUri);
        boolean hasImageOutputUriContentSchema = BitmapLoadUtils.hasContentScheme(mImageOutputUri);
        /*
         * ImageHeaderParser.copyExif with output uri as a parameter
         * uses ExifInterface constructor with FileDescriptor param for overriding output file exif info,
         * which doesn't support ExitInterface.saveAttributes call for SDK lower than 21.
         *
         * See documentation for ImageHeaderParser.copyExif and ExifInterface.saveAttributes implementation.
         */
        if (hasImageInputUriContentSchema && hasImageOutputUriContentSchema) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                ImageHeaderParser.copyExif(context, mCroppedImageWidth, mCroppedImageHeight, mImageInputUri, mImageOutputUri);
            } else {
                Log.e(TAG, "It is not possible to write exif info into file represented by \"content\" Uri if Android < LOLLIPOP");
            }
        } else if (hasImageInputUriContentSchema) {
            ImageHeaderParser.copyExif(context, mCroppedImageWidth, mCroppedImageHeight, mImageInputUri, mImageOutputPath);
        } else if (hasImageOutputUriContentSchema) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                ExifInterface originalExif = new ExifInterface(mImageInputPath);
                ImageHeaderParser.copyExif(context, originalExif, mCroppedImageWidth, mCroppedImageHeight, mImageOutputUri);
            } else {
                Log.e(TAG, "It is not possible to write exif info into file represented by \"content\" Uri if Android < LOLLIPOP");
            }
        } else {
            ExifInterface originalExif = new ExifInterface(mImageInputPath);
            ImageHeaderParser.copyExif(originalExif, mCroppedImageWidth, mCroppedImageHeight, mImageOutputPath);
        }
    }

    private void saveImage(Context context, Bitmap croppedBitmap) throws IOException {
        try (OutputStream output = context.getContentResolver().openOutputStream(mImageOutputUri, READ_WRITE_AND_TRUNCATE)) {
            if (output == null) throw new IOException("Could not open crop destination");
            if (!croppedBitmap.compress(mCompressFormat, mCompressQuality, output)) {
                throw new IOException("Could not encode cropped image");
            }
        }
    }

    /**
     * Check whether an image should be cropped at all or just file can be copied to the destination path.
     * For each 1000 pixels there is one pixel of error due to matrix calculations etc.
     *
     * @param width  - crop area width
     * @param height - crop area height
     * @return - true if image must be cropped, false - if original image fits requirements
     */
    private boolean shouldCrop(int width, int height) {
        int pixelError = 1;
        pixelError += Math.round(Math.max(width, height) / 1000f);
        return (mMaxResultImageSizeX > 0 && mMaxResultImageSizeY > 0)
                || Math.abs(mCropRect.left - mCurrentImageRect.left) > pixelError
                || Math.abs(mCropRect.top - mCurrentImageRect.top) > pixelError
                || Math.abs(mCropRect.bottom - mCurrentImageRect.bottom) > pixelError
                || Math.abs(mCropRect.right - mCurrentImageRect.right) > pixelError
                || mCurrentAngle != 0;
    }

    @Override
    protected void onPostExecute(@Nullable Throwable t) {
        if (mCropCallback != null) {
            if (t == null) {
                mCropCallback.onBitmapCropped(mImageOutputUri, cropOffsetX, cropOffsetY, mCroppedImageWidth, mCroppedImageHeight);
            } else {
                mCropCallback.onCropFailure(t);
            }
        }
    }

}
